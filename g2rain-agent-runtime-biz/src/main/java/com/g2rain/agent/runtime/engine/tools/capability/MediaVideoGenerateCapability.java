package com.g2rain.agent.runtime.engine.tools.capability;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dto.MediaGenerationAddDto;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.service.MediaGenerationService;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.utils.Strings;
import com.g2rain.common.web.PrincipalContextHolder;
import com.g2rain.model.nexus.dto.VideoGenerationRequest;
import com.g2rain.model.nexus.enums.VideoImageRole;
import com.g2rain.model.nexus.vo.VideoGenerationResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 能力工具：按文字描述提交视频生成；本轮答复只挂带 {@code generationId} 的 VIDEO 附件。
 *
 * @author alpha
 * @since 2026/12/17
 */
@Component
public class MediaVideoGenerateCapability implements Capability {

    /**
     * 入参：画面描述。
     */
    private static final String ARG_PROMPT = "prompt";

    /**
     * 入参：可选时长（秒）。
     */
    private static final String ARG_SECONDS = "seconds";

    /**
     * 入参：可选尺寸或比例。
     */
    private static final String ARG_SIZE = "size";

    /**
     * 入参：本会话参考图片文件 ID。
     */
    private static final String ARG_IMAGE_FILE_IDS = "imageFileIds";

    /**
     * 入参：参考图用法。
     */
    private static final String ARG_IMAGE_ROLE = "imageRole";

    /**
     * 模型网关。
     */
    private final ModelGateway modelGateway;

    /**
     * 异步生成记录。
     */
    private final MediaGenerationService mediaGenerations;

    /**
     * 每轮条数与超时。
     */
    private final RuntimeProperties properties;

    /**
     * 本轮媒体：把会话图片收成参考图 data URL。
     */
    private final TurnMediaSupport media;

    /**
     * 启动时固定的工具说明。
     */
    private final CapabilitySpec spec;

    /**
     * @param modelGateway     模型网关
     * @param mediaGenerations 异步生成记录
     * @param properties       运行时配置
     * @param media            媒体支持
     */
    public MediaVideoGenerateCapability(ModelGateway modelGateway, MediaGenerationService mediaGenerations,
                                        RuntimeProperties properties, TurnMediaSupport media) {
        this.modelGateway = modelGateway;
        this.mediaGenerations = mediaGenerations;
        this.properties = properties;
        this.media = media;
        this.spec = new CapabilitySpec(
            "builtin_media_video",
            "生成视频",
            "根据文字描述提交视频生成。任务异步完成，完成后会出现在对话附件中。",
            inputSchema(),
            false,
            ToolKind.SESSION,
            "按描述生成视频",
            "写清画面内容；可选 seconds、size。本轮条数有上限。要以会话中的图片为参考时传 imageFileIds，并指定 imageRole。");
    }

    @Override
    public CapabilitySpec spec() {
        return spec;
    }

    @Override
    public CapabilityResult call(CapabilityCall call) {
        JsonNode arguments = call.arguments();
        if (!arguments.isObject()) {
            return CapabilityResult.failure("缺少 prompt", "提供画面描述");
        }
        JsonNode promptNode = arguments.get(ARG_PROMPT);
        if (Objects.isNull(promptNode) || Strings.isBlank(promptNode.asString())) {
            return CapabilityResult.failure("缺少 prompt", "提供画面描述");
        }
        String prompt = promptNode.asString().trim();
        String seconds = optionalString(arguments.get(ARG_SECONDS));
        String size = optionalString(arguments.get(ARG_SIZE));
        JsonNode idsNode = arguments.get(ARG_IMAGE_FILE_IDS);
        int imageCount = Objects.nonNull(idsNode) && idsNode.isArray() ? idsNode.size() : 0;
        String imageRoleRaw = optionalString(arguments.get(ARG_IMAGE_ROLE));
        // 传了参考图文件 ID 就必须带 imageRole
        if (imageCount > 0 && Objects.isNull(imageRoleRaw)) {
            return CapabilityResult.failure("缺少 imageRole", "生成视频带参考图时请指定 imageRole");
        }
        VideoImageRole imageRole = null;
        if (Objects.nonNull(imageRoleRaw)) {
            try {
                imageRole = VideoImageRole.valueOf(imageRoleRaw);
            } catch (IllegalArgumentException ex) {
                return CapabilityResult.failure("imageRole 无效", "请使用 FIRST_FRAME 或 REFERENCE");
            }
        }
        // 首帧只能正好 1 张
        if (imageRole == VideoImageRole.FIRST_FRAME && imageCount != 1) {
            return CapabilityResult.failure("首帧参考图必须正好 1 张", "FIRST_FRAME 只能传 1 张图片");
        }
        int max = properties.getMedia().getVideoMaxPerTurn();
        if (countVideos(call.context().replyAttachments()) >= max) {
            return CapabilityResult.failure("本轮生成视频已达上限", "本轮不要再生成视频");
        }
        try {
            VideoGenerationRequest request = new VideoGenerationRequest();
            request.setPrompt(prompt);
            if (Objects.nonNull(seconds)) {
                request.setSeconds(seconds);
            }
            if (Objects.nonNull(size)) {
                request.setSize(size);
            }
            List<String> images = media.referenceImages(idsNode, call.context());
            if (Collections.isNotEmpty(images)) {
                request.setImages(images);
                request.setImageRole(imageRole);
            }
            VideoGenerationResponse response = modelGateway.submitVideo(request);
            if (Strings.isBlank(response.getId())) {
                return CapabilityResult.failure("没有得到任务 ID", "换个描述再试一次");
            }
            LocalDateTime deadline = Moments.now().plus(properties.getMedia().getVideoTimeout());
            MediaGenerationAddDto add = new MediaGenerationAddDto();
            add.setOrganId(call.context().organId());
            add.setUserId(call.context().userId());
            add.setConversationId(call.context().conversationId());
            add.setTraceId(PrincipalContextHolder.require().getTraceId());
            add.setProviderTaskId(response.getId().trim());
            add.setStatus(AttachmentStatus.GENERATING.name());
            add.setDeadline(deadline);
            Long generationId = mediaGenerations.add(add);
            // 带 GENERATING 下发，前端据此轮询；读出时仍按 generationId 回填实际状态
            call.context().attach(new Attachment(AttachmentType.VIDEO, "", "", null, generationId,
                AttachmentStatus.GENERATING));
            return CapabilityResult.success(ReactPrompt.MEDIA_VIDEO_SUBMITTED);
        } catch (BusinessException ex) {
            return CapabilityResult.failure(ex.getMessage(), ReactPrompt.MEDIA_FAILURE_NEXT);
        }
    }

    /**
     * 本轮答复上已有的 VIDEO 条数。
     *
     * @param attachments 本轮附件
     * @return 条数
     */
    private static int countVideos(List<Attachment> attachments) {
        int count = 0;
        for (Attachment attachment : attachments) {
            if (attachment.type() == AttachmentType.VIDEO) {
                count++;
            }
        }
        return count;
    }

    /**
     * @param node JSON 节点；可空
     * @return 非空白字符串；否则 {@code null}
     */
    private static @Nullable String optionalString(@Nullable JsonNode node) {
        if (Objects.isNull(node) || Strings.isBlank(node.asString())) {
            return null;
        }
        return node.asString().trim();
    }

    /**
     * 入参 Schema：prompt 必填，seconds、size、imageFileIds、imageRole 可选。
     *
     * @return JSON Schema
     */
    private static JsonNode inputSchema() {
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        ObjectNode prompt = properties.putObject(ARG_PROMPT);
        prompt.put("type", "string");
        prompt.put("description", "画面描述");
        ObjectNode seconds = properties.putObject(ARG_SECONDS);
        seconds.put("type", "string");
        seconds.put("description", "时长（秒）");
        ObjectNode size = properties.putObject(ARG_SIZE);
        size.put("type", "string");
        size.put("description", "输出尺寸或比例");
        ObjectNode imageFileIds = properties.putObject(ARG_IMAGE_FILE_IDS);
        imageFileIds.put("type", "array");
        imageFileIds.put("description", "本会话中作为参考的图片文件 ID");
        imageFileIds.putObject("items").put("type", "integer");
        ObjectNode imageRole = properties.putObject(ARG_IMAGE_ROLE);
        imageRole.put("type", "string");
        imageRole.put("description",
            "FIRST_FRAME 以该图作为视频开头画面（仅 1 张）；REFERENCE 让视频中的主体保持参考图的样子");
        ArrayNode roleEnum = imageRole.putArray("enum");
        for (VideoImageRole role : VideoImageRole.values()) {
            roleEnum.add(role.name());
        }
        schema.putArray("required").add(ARG_PROMPT);
        return schema;
    }
}
