package com.nft.platform.ipfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nft.platform.config.IpfsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * Kubo IPFS HTTP API 实现。
 *
 * <p>流程：POST /api/v0/add（multipart 上传，同时带 pin=true）→ 解析返回的 Hash 作为 CID
 * → POST /api/v0/pin/add?arg=&lt;cid&gt; 显式固定 → 校验返回的 Pins 数组包含该 CID。
 * 任何一步失败都抛 {@link IpfsUnavailableException}，绝不返回本地生成的假 CID。</p>
 */
@Service
public class IpfsServiceImpl implements IpfsService {

    private static final Logger log = LoggerFactory.getLogger(IpfsServiceImpl.class);

    private final String apiUrl;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Duration requestTimeout;

    public IpfsServiceImpl(IpfsProperties properties, ObjectMapper objectMapper) {
        String configured = properties.getApiUrl();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("缺少 IPFS API 地址配置（app.ipfs.api-url / IPFS_API_URL）");
        }
        this.apiUrl = configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured;
        this.objectMapper = objectMapper;
        this.requestTimeout = Duration.ofSeconds(Math.max(1, properties.getRequestTimeoutSeconds()));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(1, properties.getConnectTimeoutSeconds())))
                .build();
    }

    @Override
    public String addAndPin(byte[] content, String filename, String contentType) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("上传内容不能为空");
        }
        String cid = add(content, sanitizeFilename(filename), contentType);
        pin(cid);
        log.info("IPFS 已写入并 pin：filename={}, cid={}", filename, cid);
        return cid;
    }

    /** 调用 /api/v0/add 上传内容并解析 CID。 */
    private String add(byte[] content, String filename, String contentType) {
        String boundary = "----nft-ipfs-" + UUID.randomUUID();
        byte[] body = buildMultipartBody(boundary, content, filename, contentType);
        String url = apiUrl + "/api/v0/add?pin=true&cid-version=1&quieter=false";
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(requestTimeout)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<String> response = send(request, "add");
        String responseBody = response.body() == null ? "" : response.body().trim();
        if (responseBody.isEmpty()) {
            throw new IpfsUnavailableException("IPFS add 返回空响应，无法获得 CID");
        }
        try {
            // Kubo 在流式模式下可能逐行返回 JSON；单文件上传取第一行有效 JSON 即可
            String firstLine = responseBody.split("\\r?\\n")[0].trim();
            JsonNode node = objectMapper.readTree(firstLine);
            String cid = node.path("Hash").asText("");
            if (cid.isBlank()) {
                throw new IpfsUnavailableException("IPFS add 响应缺少 Hash 字段");
            }
            return cid;
        } catch (IpfsUnavailableException e) {
            throw e;
        } catch (Exception e) {
            throw new IpfsUnavailableException("IPFS add 响应解析失败: " + abbreviate(responseBody), e);
        }
    }

    /** 显式调用 /api/v0/pin/add 固定 CID，并校验响应中的 Pins 列表。 */
    private void pin(String cid) {
        String url = apiUrl + "/api/v0/pin/add?arg=" + URLEncoder.encode(cid, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(requestTimeout)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> response = send(request, "pin/add");
        String responseBody = response.body() == null ? "" : response.body().trim();
        try {
            JsonNode node = objectMapper.readTree(responseBody);
            JsonNode pins = node.path("Pins");
            boolean pinned = false;
            if (pins.isArray()) {
                for (JsonNode pin : pins) {
                    if (cid.equals(pin.asText())) {
                        pinned = true;
                        break;
                    }
                }
            }
            if (!pinned) {
                throw new IpfsUnavailableException("IPFS pin 校验失败：响应 Pins 不包含 CID " + cid);
            }
        } catch (IpfsUnavailableException e) {
            throw e;
        } catch (Exception e) {
            throw new IpfsUnavailableException("IPFS pin 响应解析失败: " + abbreviate(responseBody), e);
        }
    }

    private HttpResponse<String> send(HttpRequest request, String action) {
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IpfsUnavailableException("IPFS " + action + " 失败：HTTP " + response.statusCode()
                        + " " + abbreviate(response.body() == null ? "" : response.body()));
            }
            return response;
        } catch (IpfsUnavailableException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IpfsUnavailableException("IPFS " + action + " 被中断", e);
        } catch (IOException e) {
            throw new IpfsUnavailableException("IPFS 节点不可达（" + action + "）: " + e.getMessage(), e);
        }
    }

    private static byte[] buildMultipartBody(String boundary, byte[] content, String filename, String contentType) {
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        String footer = "\r\n--" + boundary + "--\r\n";
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 256);
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write(content);
            out.write(footer.getBytes(StandardCharsets.UTF_8));
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("构造 IPFS 上传请求失败", e);
        }
    }

    /** 去掉文件名中的引号、换行等，避免破坏 multipart 头 */
    private static String sanitizeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "file";
        }
        String cleaned = filename.replaceAll("[\\r\\n\"\\\\/]", "_").trim();
        return cleaned.isEmpty() ? "file" : cleaned;
    }

    /** 响应摘要截断，避免把大段响应体写进日志或异常 */
    private static String abbreviate(String text) {
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= 200 ? singleLine : singleLine.substring(0, 200) + "...";
    }
}
