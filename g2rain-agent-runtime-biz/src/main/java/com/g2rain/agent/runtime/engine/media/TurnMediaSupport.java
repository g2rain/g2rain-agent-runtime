package com.g2rain.agent.runtime.engine.media;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.dto.MediaGenerationSelectDto;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.service.MediaGenerationService;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.spi.CapabilityContext;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.agent.runtime.vo.MediaGenerationVo;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.concurrent.ContextExecutors;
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
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * 本轮用户媒体：校验附件、生成描述、决定形态 A/B 并组装内容块。
 *
 * <p>描述请求、文件内容与形态切换集中在这里，避免流水线和状态门面各自再写一遍。</p>
 *
 * @author alpha
 * @since 2026/12/17
 */
@Component
public class TurnMediaSupport {

    /**
     * 图片 MIME 前缀。
     */
    private static final String IMAGE_PREFIX = "image/";

    /**
     * 视频 MIME 前缀。
     */
    private static final String VIDEO_PREFIX = "video/";

    /**
     * 文件库：校验、取内容、签发链接。
     */
    private final FileObjectClient files;

    /**
     * 描述与看图走模型网关。
     */
    private final ModelGateway modelGateway;

    /**
     * 单轮附件数与图片大小上限。
     */
    private final RuntimeProperties properties;

    /**
     * 描述写回后刷热态。延迟注入，避免和状态门面互相构造。
     */
    private final RuntimeStateFacade stateFacade;

    /**
     * 异步生成记录：读出附件时按 generationId 回填状态与文件 ID。
     */
    private final MediaGenerationService mediaGenerations;

    /**
     * @param files            文件库客户端
     * @param modelGateway     模型网关
     * @param properties       运行时配置
     * @param stateFacade      状态门面，描述写回后 flush
     * @param mediaGenerations 异步生成记录
     */
    public TurnMediaSupport(FileObjectClient files, ModelGateway modelGateway, RuntimeProperties properties,
                            @Lazy RuntimeStateFacade stateFacade, MediaGenerationService mediaGenerations) {
        this.files = files;
        this.modelGateway = modelGateway;
        this.properties = properties;
        this.stateFacade = stateFacade;
        this.mediaGenerations = mediaGenerations;
    }

    /**
     * 按 {@code generationId} 批量查 {@code media_generation}，回填附件的 {@code status} 与 {@code fileId}。
     * <p>
     * 消息里只存 {@code generationId}；查消息、查附件、每轮开始回填会话对话共用本方法。
     * </p>
     *
     * @param items   带附件的对象（消息 VO、对话消息等）
     * @param getter  取附件列表
     * @param setter  写回回填后的附件列表
     * @param <T>     消息类型
     */
    public <T> void hydrateGenerationFields(List<T> items, Function<T, @Nullable List<Attachment>> getter,
                                            BiConsumer<T, List<Attachment>> setter) {
        if (Collections.isEmpty(items)) {
            return;
        }
        // 收集全部 generationId，一次批量查询
        Set<Long> generationIds = new HashSet<>();
        for (T item : items) {
            List<Attachment> attachments = getter.apply(item);
            if (Collections.isEmpty(attachments)) {
                continue;
            }
            for (Attachment attachment : attachments) {
                if (Objects.nonNull(attachment.generationId())) {
                    generationIds.add(attachment.generationId());
                }
            }
        }
        if (generationIds.isEmpty()) {
            return;
        }
        MediaGenerationSelectDto select = new MediaGenerationSelectDto();
        select.setIds(generationIds);
        Map<Long, MediaGenerationVo> byId = new LinkedHashMap<>();
        for (MediaGenerationVo row : mediaGenerations.selectList(select)) {
            byId.put(row.getId(), row);
        }
        for (T item : items) {
            List<Attachment> attachments = getter.apply(item);
            if (Collections.isEmpty(attachments)) {
                continue;
            }
            List<Attachment> hydrated = new ArrayList<>(attachments.size());
            for (Attachment attachment : attachments) {
                Long generationId = attachment.generationId();
                if (Objects.isNull(generationId)) {
                    hydrated.add(attachment);
                    continue;
                }
                MediaGenerationVo row = byId.get(generationId);
                if (Objects.isNull(row)) {
                    hydrated.add(attachment);
                    continue;
                }
                AttachmentStatus status = parseGenerationStatus(row.getStatus());
                Long fileId = Objects.nonNull(row.getFileId()) ? row.getFileId() : attachment.fileId();
                hydrated.add(new Attachment(
                    attachment.type(), attachment.title(), attachment.content(), fileId, generationId, status));
            }
            setter.accept(item, List.copyOf(hydrated));
        }
    }

    /**
     * 把库里的状态字符串收成枚举；无法识别时为空。
     *
     * @param raw 状态文本；可空
     * @return 枚举；无法识别为 {@code null}
     */
    private static @Nullable AttachmentStatus parseGenerationStatus(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }
        try {
            return AttachmentStatus.valueOf(raw.trim());
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    /**
     * 校验本轮文件并挂到已追加的用户消息上。没有文件时直接返回。
     *
     * @param request 本轮请求
     * @param turn    已写入用户消息的本轮视图
     */
    public void bindUserAttachments(TurnRequest request, TurnScope turn) {
        List<Long> fileIds = request.getFileIds();
        // 没带附件：用户消息保持原样
        if (Collections.isEmpty(fileIds)) {
            return;
        }
        // 超过单轮上限，按附件无效拒绝
        if (fileIds.size() > properties.getMedia().getMaxAttachmentsPerTurn()) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }

        Map<Long, FileObjectVo> byId = filesById(fileIds);
        List<Attachment> attachments = new ArrayList<>(fileIds.size());
        for (Long fileId : fileIds) {
            FileObjectVo file = byId.get(fileId);
            // 查不到、机构不符或类型不对都是无效附件
            if (Objects.isNull(file) || !Objects.equals(file.getOrganId(), turn.organId())) {
                throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
            }
            attachments.add(toAttachment(file));
        }
        DialogueMessage message = userMessage(turn);
        // begin 应已追加用户消息；找不到就无法挂附件
        if (Objects.isNull(message)) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        message.setAttachments(List.copyOf(attachments));
    }

    /**
     * 意图判断前，为本轮还没有描述的图片/视频各生成一次描述并写回。
     *
     * @param ctx 本轮上下文
     */
    public void describeNewAttachments(TurnContext ctx) {
        TurnScope turn = ctx.getTurn();
        String question = Objects.toString(ctx.getRequest().getUserInput(), "");
        List<Described> described = new ArrayList<>();
        List<Attachment> pending = new ArrayList<>();
        for (Attachment attachment : turn.turnUserMediaAttachments()) {
            // 已有描述的不再请求，本轮和后续轮次直接复用
            if (Objects.isNull(attachment.fileId()) || Strings.isNotBlank(attachment.content())) {
                continue;
            }
            String prior = priorDescription(turn, attachment.fileId());
            if (Strings.isNotBlank(prior)) {
                // 会话里这份文件已经描述过：抄过来，不再调模型
                described.add(new Described(attachment.fileId(), prior));
                continue;
            }
            pending.add(attachment);
        }
        BusinessException failure = null;
        if (Collections.isNotEmpty(pending)) {
            // 多张图并发描述；子线程须带上主体上下文（租户等），结果回到当前线程再改会话，避免并发改消息
            try (ExecutorService executor = ContextExecutors.virtualPerTask()) {
                List<Future<Described>> futures = new ArrayList<>(pending.size());
                for (Attachment attachment : pending) {
                    futures.add(ContextExecutors.submit(executor, () -> describeOne(turn, attachment, question)));
                }
                for (Future<Described> future : futures) {
                    try {
                        described.add(join(future));
                    } catch (BusinessException ex) {
                        // 记下第一笔失败，已成功的描述仍然写回
                        if (Objects.isNull(failure)) {
                            failure = ex;
                        }
                    }
                }
            }
        }
        for (Described item : described) {
            turn.updateUserAttachmentContent(item.fileId(), item.text());
        }
        if (Collections.isNotEmpty(described)) {
            // 描述进了用户消息，刷回热态供后续轮次复用
            stateFacade.flush(turn);
        }
        if (Objects.nonNull(failure)) {
            throw failure;
        }
    }

    /**
     * 当前对话能否走形态 A（描述之外再带原图/原视频）。
     *
     * <p>没有媒体或已经降为形态 B 时走 B。未指定模型时走 A：请求会带
     * {@link #requiredCapabilities} 让模型服务选能看的模型，没有则直接报错。
     * 指定了模型时，只有容量明确支持本轮全部媒体类型才走 A；不支持或未知都走 B，不拿原图去试。</p>
     *
     * @param turn  本轮视图
     * @param model 本轮对话模型；可空
     * @return 可以带内容块时为 {@code true}
     */
    public boolean preferFormA(TurnScope turn, @Nullable String model) {
        List<ModelCapability> media = mediaCapabilities(turn);
        if (media.isEmpty()) {
            return false;
        }
        if (Strings.isBlank(model)) {
            return true;
        }
        ModelCapacity capacity = turn.capacityFor(model);
        if (Objects.isNull(capacity)) {
            return false;
        }
        for (ModelCapability capability : media) {
            if (capability == ModelCapability.VISION && !Boolean.TRUE.equals(capacity.vision())) {
                return false;
            }
            if (capability == ModelCapability.VIDEO && !Boolean.TRUE.equals(capacity.video())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 对话类调用需声明的多模态能力：未指定模型且本轮要带原图/原视频时，按本轮媒体类型声明。
     *
     * <p>与 {@link #preferFormA} 同条件，保证带内容块的请求一定落到能看的模型上。</p>
     *
     * @param turn  本轮视图
     * @param model 本轮对话模型；可空
     * @return 能力列表；指定了模型、没有媒体或已降为形态 B 时为空
     */
    public static List<ModelCapability> requiredCapabilities(TurnScope turn, @Nullable String model) {
        if (Strings.isNotBlank(model)) {
            return List.of();
        }
        return mediaCapabilities(turn);
    }

    /**
     * 本轮用户媒体需要的能力；已降为形态 B 时为空。
     *
     * @param turn 本轮视图
     * @return 去重后的能力列表
     */
    private static List<ModelCapability> mediaCapabilities(TurnScope turn) {
        if (turn.mediaFormB()) {
            return List.of();
        }
        List<ModelCapability> capabilities = new ArrayList<>();
        for (Attachment attachment : turn.turnUserMediaAttachments()) {
            ModelCapability capability = switch (attachment.type()) {
                case IMAGE -> ModelCapability.VISION;
                case VIDEO -> ModelCapability.VIDEO;
                case REPORT, TABLE -> null;
            };
            if (Objects.nonNull(capability) && !capabilities.contains(capability)) {
                capabilities.add(capability);
            }
        }
        return List.copyOf(capabilities);
    }

    /**
     * 本轮用户媒体的内容块。图片用缓存或 data URL，视频用授权链接。
     *
     * @param turn 本轮视图
     * @return 内容块；没有媒体时为空列表
     */
    public List<ContentPart> mediaParts(TurnScope turn) {
        List<ContentPart> parts = new ArrayList<>();
        for (Attachment attachment : turn.turnUserMediaAttachments()) {
            Long fileId = attachment.fileId();
            if (Objects.isNull(fileId)) {
                continue;
            }
            if (attachment.type() == AttachmentType.VIDEO) {
                parts.add(ContentPart.videoUrl(videoLink(fileId)));
                continue;
            }
            if (attachment.type() == AttachmentType.IMAGE) {
                String cached = turn.cachedImageDataUrl(fileId);
                // 描述阶段已经取过内容就复用，不再打文件库
                String dataUrl = Strings.isNotBlank(cached)
                    ? cached : imageDataUrl(turn, fileId, contentTypeOf(fileId, turn.organId()));
                parts.add(ContentPart.imageUrl(dataUrl));
            }
        }
        return List.copyOf(parts);
    }

    /**
     * 文本用户消息；形态 A 时附上本轮媒体内容块。
     *
     * @param text  文本
     * @param turn  本轮视图
     * @param model 对话模型；可空
     * @return 用户消息
     */
    public ChatMessage userMessageWithOptionalMedia(String text, TurnScope turn, @Nullable String model) {
        ChatMessage message = ChatMessages.user(Objects.toString(text, ""));
        // 形态 B 或没有媒体：只留文本
        if (preferFormA(turn, model)) {
            List<ContentPart> parts = mediaParts(turn);
            if (Collections.isNotEmpty(parts)) {
                message.setParts(parts);
            }
        }
        return message;
    }

    /**
     * 按 MIME 判断所需模型能力；既不是图片也不是视频时返回 null。
     *
     * @param contentType 文件 content_type；可空
     * @return {@link ModelCapability#VISION}、{@link ModelCapability#VIDEO}，或 null
     */
    public static @Nullable ModelCapability capabilityOf(@Nullable String contentType) {
        String mime = Strings.toLowerCase(contentType);
        if (Strings.isBlank(mime)) {
            return null;
        }
        if (mime.startsWith(IMAGE_PREFIX)) {
            return ModelCapability.VISION;
        }
        if (mime.startsWith(VIDEO_PREFIX)) {
            return ModelCapability.VIDEO;
        }
        return null;
    }

    /**
     * 按 ID 取本机构的文件；查不到或机构不符按附件无效。
     *
     * @param organId 机构 ID
     * @param fileId  文件 ID
     * @return 文件
     */
    public FileObjectVo loadOwned(Long organId, long fileId) {
        Result<List<FileObjectVo>> result = files.selectByIds(List.of(fileId));
        // 文件库调用失败按依赖不可用
        if (Objects.isNull(result) || result.getStatus() != Result.STATUS_SUCCESS) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "file select");
        }
        // 空结果：附件无效
        if (Collections.isEmpty(result.getData())) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        for (FileObjectVo file : result.getData()) {
            // 同时对上 ID 与机构才算本机构文件
            if (Objects.equals(file.getId(), fileId) && Objects.equals(file.getOrganId(), organId)) {
                return file;
            }
        }
        throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
    }

    /**
     * 把本会话里的一张图片收成 data URL，供图片/视频生成当参考图。
     * <p>
     * 文件必须已出现在本会话，且 MIME 是图片；否则按附件无效。
     * </p>
     *
     * @param context 能力调用现场（会话文件归属与机构）
     * @param fileId  本会话图片文件 ID
     * @return 图片 data URL
     */
    public String referenceImageDataUrl(CapabilityContext context, long fileId) {
        // 不是本会话附件或生成结果：不能当参考图
        if (!context.conversationContainsFile(fileId)) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        FileObjectVo file = loadOwned(context.organId(), fileId);
        // 非图片（如视频）不能作参考图
        if (capabilityOf(file.getContentType()) != ModelCapability.VISION) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        return imageDataUrl(null, fileId, file.getContentType());
    }

    /**
     * 把入参里的文件 ID 收成参考图 data URL；节点为空、不是数组或为空数组时返回空列表。
     *
     * @param idsNode imageFileIds 节点；可空
     * @param context 能力调用现场
     * @return data URL 列表
     */
    public List<String> referenceImages(@Nullable JsonNode idsNode, CapabilityContext context) {
        // 没传、不是数组、空数组：没有参考图
        if (Objects.isNull(idsNode) || !idsNode.isArray() || idsNode.isEmpty()) {
            return List.of();
        }
        List<String> images = new ArrayList<>(idsNode.size());
        for (JsonNode idNode : idsNode) {
            images.add(referenceImageDataUrl(context, idNode.longValue()));
        }
        return images;
    }

    /**
     * 取图片 data URL：本轮缓存命中则直接返回，否则读内容并缓存。
     *
     * @param turn        本轮视图；可空，空则不读写本轮缓存
     * @param fileId      文件库 ID
     * @param contentType MIME；可空
     * @return data URL
     */
    public String imageDataUrl(@Nullable TurnScope turn, Long fileId, @Nullable String contentType) {
        if (Objects.nonNull(turn)) {
            String cached = turn.cachedImageDataUrl(fileId);
            if (Strings.isNotBlank(cached)) {
                return cached;
            }
        }
        byte[] bytes = readContent(fileId);
        String mime = Strings.isBlank(contentType) ? "application/octet-stream" : contentType.trim();
        // data URL 带 MIME，模型按图片解析
        String dataUrl = "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        if (Objects.nonNull(turn)) {
            turn.cacheImageDataUrl(fileId, dataUrl);
        }
        return dataUrl;
    }

    /**
     * 签发视频授权链接。
     *
     * @param fileId 文件库 ID
     * @return 授权 URL
     */
    public String videoLink(Long fileId) {
        Result<String> result = files.link(fileId);
        // 文件库调用失败按依赖不可用
        if (Objects.isNull(result) || result.getStatus() != Result.STATUS_SUCCESS) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "file link");
        }
        // 成功但没有地址：附件无法给模型看
        if (Strings.isBlank(result.getData())) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        return result.getData();
    }

    /**
     * 对一个附件发一次描述请求。无看图模型时原样抛出。
     *
     * @param turn       本轮视图
     * @param attachment 待描述附件
     * @param question   用户问题，给描述做参照
     * @return 文件 ID 与描述
     */
    private Described describeOne(TurnScope turn, Attachment attachment, String question) {
        Long fileId = attachment.fileId();
        // 进入 pending 前已滤掉无 fileId；此处再挡一次给空值分析
        if (Objects.isNull(fileId)) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        FileObjectVo file = loadOwned(turn.organId(), fileId);
        ModelCapability require = capabilityOf(file.getContentType());
        ContentPart part;
        if (require == ModelCapability.VIDEO) {
            part = ContentPart.videoUrl(videoLink(fileId));
        } else if (require == ModelCapability.VISION) {
            part = ContentPart.imageUrl(imageDataUrl(turn, fileId, file.getContentType()));
        } else {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        ChatMessage user = ChatMessages.user(ReactPrompt.MEDIA_DESCRIBE_USER.formatted(question));
        user.setParts(List.of(part));
        ChatCompletionRequest request = ChatCompletionRequests.of()
            .system(ReactPrompt.MEDIA_DESCRIBE_SYSTEM)
            .message(user)
            .build();
        // 不指定对话模型，由 Require 挑选能看图/看视频的模型
        ChatCompletionResponse response = modelGateway.chat(
            ModelUse.MEDIA_DESCRIBE, null, request, null, List.of(require));
        return new Described(fileId, assistantText(response));
    }

    /**
     * 按 ID 批量取文件并做成 ID 索引。调用失败按依赖不可用。
     *
     * @param fileIds 文件 ID
     * @return 文件 ID → 文件
     */
    private Map<Long, FileObjectVo> filesById(List<Long> fileIds) {
        Result<List<FileObjectVo>> result = files.selectByIds(fileIds);
        if (Objects.isNull(result) || result.getStatus() != Result.STATUS_SUCCESS) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "file select");
        }
        Map<Long, FileObjectVo> byId = new LinkedHashMap<>();
        for (FileObjectVo file : result.getData()) {
            if (Objects.nonNull(file.getId())) {
                byId.put(file.getId(), file);
            }
        }
        return byId;
    }

    /**
     * 取 MIME，供还没缓存 data URL 时拼图片块。
     *
     * @param fileId  文件 ID
     * @param organId 本轮机构
     * @return MIME；可空
     */
    private @Nullable String contentTypeOf(Long fileId, Long organId) {
        return loadOwned(organId, fileId).getContentType();
    }

    /**
     * 读文件字节。5xx 按依赖不可用，其余失败按附件无效。
     *
     * @param fileId 文件 ID
     * @return 文件字节
     */
    private byte[] readContent(Long fileId) {
        ResponseEntity<Resource> entity = files.content(fileId);
        if (Objects.isNull(entity) || entity.getStatusCode().is5xxServerError()) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "file content");
        }
        Resource body = entity.getBody();
        if (!entity.getStatusCode().is2xxSuccessful() || Objects.isNull(body)) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        try {
            return Objects.requireNonNull(body).getContentAsByteArray();
        } catch (IOException ex) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, ex, "file content");
        }
    }

    /**
     * 把文件库记录收成用户消息附件。类型或图片大小不符时抛附件无效。
     *
     * @param file 文件
     * @return 附件，描述先留空
     */
    private Attachment toAttachment(FileObjectVo file) {
        ModelCapability capability = capabilityOf(file.getContentType());
        AttachmentType type;
        if (capability == ModelCapability.VISION) {
            Long size = file.getSize();
            long max = properties.getMedia().getMaxImageSize().toBytes();
            // 图片超限不接收；视频不看这项
            if (Objects.nonNull(size) && size > max) {
                throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
            }
            type = AttachmentType.IMAGE;
        } else if (capability == ModelCapability.VIDEO) {
            type = AttachmentType.VIDEO;
        } else {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_INVALID);
        }
        String title = Strings.defaultIfBlank(file.getName(), "");
        return new Attachment(type, title, "", file.getId());
    }

    /**
     * 会话里同一文件已有的描述（最新一条非空）。
     *
     * @param turn   本轮视图
     * @param fileId 文件 ID
     * @return 描述；没有为 {@code null}
     */
    private static @Nullable String priorDescription(TurnScope turn, Long fileId) {
        String found = null;
        List<DialogueMessage> messages = turn.allDialogue();
        if (Collections.isEmpty(messages)) {
            return null;
        }
        for (DialogueMessage message : messages) {
            if (Collections.isEmpty(message.getAttachments())) {
                continue;
            }
            for (Attachment attachment : message.getAttachments()) {
                if (Objects.equals(attachment.fileId(), fileId) && Strings.isNotBlank(attachment.content())) {
                    found = attachment.content().trim();
                }
            }
        }
        return found;
    }

    /**
     * 本轮用户消息。
     *
     * @param turn 本轮视图
     * @return 用户消息；还没登记为 {@code null}
     */
    private static @Nullable DialogueMessage userMessage(TurnScope turn) {
        String messageId = turn.userMessageId();
        if (Strings.isBlank(messageId)) {
            return null;
        }
        List<DialogueMessage> messages = turn.allDialogue();
        if (Collections.isEmpty(messages)) {
            return null;
        }
        for (DialogueMessage message : messages) {
            if (Objects.equals(message.getMessageId(), messageId)) {
                return message;
            }
        }
        return null;
    }

    /**
     * 取描述正文；空响应按依赖不可用。
     *
     * @param response 模型响应
     * @return 描述文本
     */
    private static String assistantText(ChatCompletionResponse response) {
        ChatMessage message = OpenAiChatClientConverter.firstMessage(response);
        String content = Objects.isNull(message) ? null : message.getContent();
        if (Strings.isBlank(content)) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "media describe");
        }
        return content.trim();
    }

    /**
     * 等一条描述任务结束，把包装异常还原成业务异常。
     *
     * @param future 描述任务
     * @return 描述结果
     */
    private static Described join(Future<Described> future) {
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, ex, "media describe");
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof BusinessException business) {
                throw business;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, cause, "media describe");
        }
    }

    /**
     * 一次描述的结果：文件 ID 与正文。
     *
     * @param fileId 文件 ID
     * @param text   描述
     */
    private record Described(Long fileId, String text) {
    }
}
