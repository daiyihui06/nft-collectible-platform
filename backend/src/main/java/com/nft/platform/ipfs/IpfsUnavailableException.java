package com.nft.platform.ipfs;

/** IPFS 节点不可达或 add/pin 失败，对应 HTTP 503，不静默降级。 */
public class IpfsUnavailableException extends RuntimeException {

    public IpfsUnavailableException(String message) {
        super(message);
    }

    public IpfsUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
