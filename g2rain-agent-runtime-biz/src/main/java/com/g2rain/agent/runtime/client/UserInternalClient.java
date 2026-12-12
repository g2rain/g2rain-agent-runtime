package com.g2rain.agent.runtime.client;

import com.g2rain.basis.api.UserInternalApi;
import org.springframework.cloud.openfeign.FeignClient;

/**
 * Basis 用户内部接口 Feign 客户端。
 * <p>
 * 供定时任务到点复核创建者身份；服务名 g2rain-basis，路径 /internal/user。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
@FeignClient(name = "g2rain-basis", contextId = "userInternalClient", path = "/internal/user")
public interface UserInternalClient extends UserInternalApi {

}
