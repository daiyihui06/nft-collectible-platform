package com.nft.platform.ipfs;

/** IPFS 服务接口：把图片 / 元数据 JSON 写入 Kubo 节点并 pin。 */
public interface IpfsService {

    /**
     * 上传内容到 Kubo IPFS（/api/v0/add），随后必须调用 /api/v0/pin/add 固定该 CID 并校验 pin 结果。
     *
     * @param content     文件字节
     * @param filename    文件名（写入 multipart 的 filename）
     * @param contentType MIME 类型
     * @return 内容的 IPFS CID
     * @throws IpfsUnavailableException IPFS 节点不可达、add 失败或 pin 失败
     */
    String addAndPin(byte[] content, String filename, String contentType);
}
