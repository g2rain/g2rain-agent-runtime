package com.g2rain.agent.runtime.support.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 内置工具参数角色：标在 {@code @Tool} 方法参数上，声明该参数在运行时扮演的角色。
 *
 * <p>调用方按角色取参数名，不再写死 {@code skillKey}、{@code key}、{@code question} 等字面量。
 * 例：{@code @BuiltinArg(role = Role.SUBJECT) String skillKey}。</p>
 *
 * @author alpha
 * @since 2026/12/10
 */
@Documented
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface BuiltinArg {

    /**
     * 参数角色。
     *
     * @return 角色枚举
     */
    Role role();

    /**
     * 内置工具参数在运行时的角色。
     */
    enum Role {
        /**
         * 委派目标：子步骤技能键。
         */
        SUBJECT,

        /**
         * 产出键：写入节点 output 的键名。
         */
        OUTPUT_KEY,

        /**
         * 产出值：写入节点 output 的值。
         */
        OUTPUT_VALUE,

        /**
         * 追问文案：向用户提出的问题。
         */
        QUESTION,

        /**
         * 待补字段：追问时期望用户补齐的参数名。
         */
        FIELDS
    }
}
