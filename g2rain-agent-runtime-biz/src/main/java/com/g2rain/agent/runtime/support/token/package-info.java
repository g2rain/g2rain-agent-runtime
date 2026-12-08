/**
 * token 估算：把文本、JSON 和模型消息折成带余量的 token 数。
 *
 * <p>供提示词预算和模型调用前的用量估算使用。分词用 Spring AI 的 JTokkit，余量来自运行配置。
 * 本包给出数字，提示词怎么剪由调用方处理。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
@NullMarked
package com.g2rain.agent.runtime.support.token;

import org.jspecify.annotations.NullMarked;
