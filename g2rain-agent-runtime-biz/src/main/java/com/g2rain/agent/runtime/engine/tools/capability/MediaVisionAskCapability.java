package com.g2rain.agent.runtime.engine.tools.capability;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.model.Result;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.enums.ModelCapability;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ContentPart;
import com.g2rain.model.nexus.support.ChatCompletionRequests;
import com.g2rain.model.nexus.support.ChatMessages;
import com.g2rain.model.nexus.support.OpenAiChatClientConverter;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Objects;

/**
 * 能力工具：就本会话里的一张图片或一段视频提问，返回文字回答。
 *
 * @author alpha
 * @since 2026/12/17
 */
@Component
public class MediaVisionAskCapability implements Capability {

    /**
     * 入参：文件 ID。
     */
    private static final String ARG_FILE_ID = "fileId";

    /**
     * 入参：问题。
     */
    private static final String ARG_QUESTION = "question";

    /**
     * 文件库。
     */
    private final FileObjectClient files;

    /**
     * 模型网关。
     */
    private final ModelGateway modelGateway;

    /**
     * 本轮媒体：取图片 data URL、视频链接、按 MIME 判能力。
     */
    private final TurnMediaSupport media;

    /**
     * 启动时固定的工具说明。
     */
    private final CapabilitySpec spec;

    /**
     * @param files        文件库客户端
     * @param modelGateway 模型网关
     * @param media        媒体支持
     */
    public MediaVisionAskCapability(FileObjectClient files, ModelGateway modelGateway, TurnMediaSupport media) {
        this.files = files;
        this.modelGateway = modelGateway;
        this.media = media;
        this.spec = new CapabilitySpec(
            "builtin_media_ask",
            "看图提问",
            "根据本会话中已经出现过的一张图片或一段视频回答问题。只依据画面和可见文字作答。",
            inputSchema(),
            false,
            ToolKind.SESSION,
            "针对会话里的图片或视频提问",
            "fileId 必须是本会话附件或生成结果的文件 ID；问题写清要看的内容。");
    }

    /**
     * @return 工具说明
     */
    @Override
    public CapabilitySpec spec() {
        return spec;
    }

    /**
     * 校验文件属于本会话后，带能力声明头问一次模型。
     *
     * @param call 入参与现场
     * @return 文字回答或失败
     */
    @Override
    public CapabilityResult call(CapabilityCall call) {
        JsonNode arguments = call.arguments();
        // 入参不是对象：让模型补 fileId 和 question
        if (!arguments.isObject()) {
            return CapabilityResult.failure("缺少 fileId 或 question", "同时提供文件 ID 和问题");
        }
        JsonNode fileIdNode = arguments.get(ARG_FILE_ID);
        JsonNode questionNode = arguments.get(ARG_QUESTION);
        // 文件 ID 必须是数字，问题不能是空串
        if (Objects.isNull(fileIdNode) || !fileIdNode.isNumber()
            || Objects.isNull(questionNode) || Strings.isBlank(questionNode.asString())) {
            return CapabilityResult.failure("缺少 fileId 或 question", "同时提供文件 ID 和问题");
        }
        long fileId = fileIdNode.longValue();
        String question = questionNode.asString().trim();
        // 不是本会话出现过的附件或生成结果，不能看
        if (!call.context().conversationContainsFile(fileId)) {
            return CapabilityResult.failure("文件不属于本会话", "改用本会话里出现过的附件文件 ID");
        }
        try {
            FileObjectVo file = loadOwned(call.context().organId(), fileId);
            ModelCapability require = TurnMediaSupport.capabilityOf(file.getContentType());
            ContentPart part;
            if (require == ModelCapability.VIDEO) {
                part = ContentPart.videoUrl(media.videoLink(fileId));
            } else if (require == ModelCapability.VISION) {
                part = ContentPart.imageUrl(media.imageDataUrl(null, fileId, file.getContentType()));
            } else {
                return CapabilityResult.failure("文件不存在或不是图片、视频", "换一个本会话中的图片或视频文件 ID");
            }
            ChatMessage user = ChatMessages.user(question);
            user.setParts(List.of(part));
            ChatCompletionRequest request = ChatCompletionRequests.of()
                .system(ReactPrompt.MEDIA_ASK_SYSTEM)
                .message(user)
                .build();
            // Require 按文件类型挑选能看的模型，不绑本轮对话模型
            ChatCompletionResponse response = modelGateway.chat(
                ModelUse.MEDIA_ASK, null, request, null, List.of(require));
            ChatMessage assistant = OpenAiChatClientConverter.firstMessage(response);
            String text = Objects.isNull(assistant) ? null : assistant.getContent();
            if (Strings.isBlank(text)) {
                return CapabilityResult.failure("没有得到回答", "换个问法再试一次");
            }
            return CapabilityResult.success(text.trim());
        } catch (BusinessException ex) {
            // 机构没有能看的模型：不计无进展，让节点改用文字
            if (Objects.equals(ex.getErrorCode(), RuntimeErrorCode.MEDIA_MODEL_MISSING.code())) {
                return CapabilityResult.unavailable(
                    RuntimeMessage.ERROR_MEDIA_MODEL_MISSING.text(),
                    "当前没有可用的看图模型，改为根据已有文字描述继续");
            }
            return CapabilityResult.failure(ex.getMessage(), ReactPrompt.MEDIA_FAILURE_NEXT);
        }
    }

    /**
     * 入参 Schema：fileId、question 必填。
     *
     * @return JSON Schema
     */
    private static JsonNode inputSchema() {
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        ObjectNode fileId = properties.putObject(ARG_FILE_ID);
        fileId.put("type", "integer");
        fileId.put("description", "本会话附件或生成结果的文件 ID");
        ObjectNode question = properties.putObject(ARG_QUESTION);
        question.put("type", "string");
        question.put("description", "要就该图片或视频提出的问题");
        schema.putArray("required").add(ARG_FILE_ID).add(ARG_QUESTION);
        return schema;
    }

    /**
     * 按 ID 取本机构的文件。
     *
     * @param organId 机构 ID
     * @param fileId  文件 ID
     * @return 文件；对不上时失败结果由调用方转成 capability 失败
     */
    private FileObjectVo loadOwned(Long organId, long fileId) {
        Result<List<FileObjectVo>> result = files.selectByIds(List.of(fileId));
        if (Objects.isNull(result) || result.getStatus() != Result.STATUS_SUCCESS) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "file select");
        }
        if (Collections.isEmpty(result.getData())) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        for (FileObjectVo file : result.getData()) {
            if (Objects.equals(file.getId(), fileId) && Objects.equals(file.getOrganId(), organId)) {
                return file;
            }
        }
        throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
    }
}
