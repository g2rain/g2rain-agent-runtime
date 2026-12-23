package com.g2rain.agent.runtime.engine.store;


/**
 * renew 额外续期的 key 与 TTL（毫秒）。
 *
 * @param key   Redis key
 * @param ttlMs 过期毫秒
 * @author alpha
 * @since 2026/10/3
 */
public record KeyTtl(String key, long ttlMs) {

}
