package com.g2rain.agent.runtime.client;

import com.g2rain.basis.api.FileObjectApi;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Basis 文件库接口客户端。
 * <p>
 * 供本轮附件校验、取内容与签发授权链接；服务名 g2rain-basis，路径 /file_object。
 * </p>
 *
 * @author alpha
 * @since 2026/12/17
 */
@HttpExchange("/file_object")
public interface FileObjectClient extends FileObjectApi {

}
