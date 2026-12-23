package com.nft.platform.controller;

import com.nft.platform.chain.ChainService;
import com.nft.platform.dto.AdminDtos;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 链状态接口（公开）：区块高度、节点数、合约地址、totalSupply、群组 ID，全部实时查询链上。 */
@RestController
@RequestMapping("/api/chain")
public class ChainController {

    private final ChainService chainService;

    public ChainController(ChainService chainService) {
        this.chainService = chainService;
    }

    /** 链不可达时返回 503 CHAIN_UNAVAILABLE */
    @GetMapping("/status")
    public AdminDtos.ChainStatusView status() {
        long blockNumber = chainService.getBlockNumber();
        int nodeCount = chainService.getNodeCount();
        String contractAddress = chainService.getContractAddress();
        long totalSupply = chainService.totalSupply();
        String groupId = chainService.getGroupId();
        return new AdminDtos.ChainStatusView(blockNumber, nodeCount, contractAddress, totalSupply, groupId);
    }
}
