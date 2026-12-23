// SPDX-License-Identifier: MIT
pragma solidity 0.8.11;

/// @title CollectibleRegistry - NFT 数字藏品所有权登记合约
/// @notice 合约只做一件事：登记每一份藏品（token）的归属，并允许当前持有者转移它。
///         价格、版税、挂牌、盲盒、审核、余额等业务全部在链下数据库，本合约不涉及。
/// @dev    托管钱包模式：每个用户用自己的链上地址发起交易，因此铸造者与转移发起人
///         一律取 msg.sender，函数不接收任何用于“冒充身份”的地址参数。
///         单文件自包含，不依赖 OpenZeppelin 等外部库；无管理员、无暂停、无销毁、
///         无修改元数据、无强制转移等任何特权入口。
contract CollectibleRegistry {
    // ------------------------------------------------------------------
    // 数据结构
    // ------------------------------------------------------------------

    /// @notice 单份藏品的登记记录
    struct Token {
        uint256 tokenId;      // 藏品编号，由合约自动递增，从 1 开始
        address creator;      // 铸造者，取 msg.sender，铸造后永不改变
        address owner;        // 当前持有者，铸造时等于 creator，只能通过 transfer 改变
        bytes32 metadataHash; // 藏品元数据哈希，铸造后永不改变
        string cid;           // IPFS 元数据地址（CID），铸造后永不改变
        uint256 mintedAt;     // 铸造时间，取 block.timestamp（FISCO BCOS 上为毫秒级时间戳）
        bool exists;          // 存在标记，用来区分“不存在的 tokenId”和“字段全为零的空记录”
    }

    // ------------------------------------------------------------------
    // 状态变量
    // ------------------------------------------------------------------

    /// @dev 已铸造的藏品总数，同时也作为 tokenId 的自增基准（下一个 tokenId = _totalSupply + 1）
    uint256 private _totalSupply;

    /// @dev tokenId => 藏品记录
    mapping(uint256 => Token) private _tokens;

    // ------------------------------------------------------------------
    // 事件
    // ------------------------------------------------------------------

    /// @notice 铸造新藏品时发出。tokenId、creator 加 indexed，方便后端按 tokenId / 铸造者检索
    event Minted(uint256 indexed tokenId, address indexed creator, string cid);

    /// @notice 转移藏品时发出。tokenId、from、to 全部加 indexed，方便后端按 tokenId 查流转历史、
    ///         按地址查转出 / 转入记录
    event Transferred(uint256 indexed tokenId, address indexed from, address indexed to);

    // ------------------------------------------------------------------
    // 写函数
    // ------------------------------------------------------------------

    /// @notice 铸造一份新藏品，铸造者与初始持有者均为 msg.sender
    /// @param metadataHash 藏品元数据哈希，不能为全零
    /// @param cid          IPFS 元数据地址，不能为空字符串
    /// @return tokenId     新藏品的编号（从 1 开始递增）
    /// @dev   同一系列发行多份时，每份的 metadataHash 和 cid 相同是允许的：
    ///        每份都是独立 token，靠 tokenId 区分，因此这里不做任何重复性拦截。
    function mint(bytes32 metadataHash, string calldata cid) external returns (uint256 tokenId) {
        // 参数校验：元数据哈希不能为零值，CID 不能为空
        require(metadataHash != bytes32(0), "CollectibleRegistry: metadataHash is zero");
        require(bytes(cid).length > 0, "CollectibleRegistry: cid is empty");

        // tokenId 从 1 开始自动递增
        tokenId = _totalSupply + 1;

        // 写入藏品记录：creator 与 owner 都取 msg.sender；mintedAt 取区块时间戳
        _tokens[tokenId] = Token({
            tokenId: tokenId,
            creator: msg.sender,
            owner: msg.sender,
            metadataHash: metadataHash,
            cid: cid,
            mintedAt: block.timestamp,
            exists: true
        });

        // 更新已铸造总数
        _totalSupply = tokenId;

        // 通知链下后端：新 token 已铸造
        emit Minted(tokenId, msg.sender, cid);
    }

    /// @notice 把指定藏品从当前持有者转移给 to，只有当前持有者本人可以调用
    /// @param tokenId 要转移的藏品编号
    /// @param to      接收方地址，不能是零地址，也不能是当前持有者自己
    function transfer(uint256 tokenId, address to) external {
        // 取出记录（storage 引用，后续直接修改链上状态）
        Token storage token = _tokens[tokenId];

        // 校验 1：token 必须已经铸造
        require(token.exists, "CollectibleRegistry: token does not exist");
        // 校验 2：发起人必须是当前持有者本人（取 msg.sender，不接受传入的 from）
        require(msg.sender == token.owner, "CollectibleRegistry: caller is not owner");
        // 校验 3：接收方不能是零地址，避免藏品被转到无法控制的地址
        require(to != address(0), "CollectibleRegistry: to is zero address");
        // 校验 4：接收方不能是当前持有者自己，避免无意义的“自转”
        require(to != token.owner, "CollectibleRegistry: to is current owner");

        // 记录转出方，随后只更新 owner；creator 与元数据字段保持不变
        address from = token.owner;
        token.owner = to;

        // 通知链下后端：持有权已变更
        emit Transferred(tokenId, from, to);
    }

    // ------------------------------------------------------------------
    // 只读函数
    // ------------------------------------------------------------------

    /// @notice 查询某份藏品的当前持有者
    /// @param tokenId 藏品编号
    /// @return 当前持有者地址
    function ownerOf(uint256 tokenId) external view returns (address) {
        Token storage token = _tokens[tokenId];
        // token 不存在时直接拒绝，而不是返回零地址
        require(token.exists, "CollectibleRegistry: token does not exist");
        return token.owner;
    }

    /// @notice 查询某份藏品的全部字段
    /// @param tokenId 藏品编号
    /// @return id          藏品编号（与入参 tokenId 相同）
    /// @return creator     铸造者
    /// @return owner       当前持有者
    /// @return metadataHash 元数据哈希
    /// @return cid         IPFS 元数据地址
    /// @return mintedAt    铸造时间（FISCO BCOS 上为毫秒级时间戳）
    /// @return exists      存在标记，能走到这里必然为 true
    function getToken(uint256 tokenId)
        external
        view
        returns (
            uint256 id,
            address creator,
            address owner,
            bytes32 metadataHash,
            string memory cid,
            uint256 mintedAt,
            bool exists
        )
    {
        Token storage token = _tokens[tokenId];
        // token 不存在时直接拒绝
        require(token.exists, "CollectibleRegistry: token does not exist");
        return (
            token.tokenId,
            token.creator,
            token.owner,
            token.metadataHash,
            token.cid,
            token.mintedAt,
            token.exists
        );
    }

    /// @notice 查询已铸造的藏品总数
    /// @return 已铸造总数（也等于最后一个已分配的 tokenId）
    function totalSupply() external view returns (uint256) {
        return _totalSupply;
    }
}
