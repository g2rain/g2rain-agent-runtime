package com.g2rain.agent.runtime.engine.tools.capability;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.basis.dto.FileImportDto;
import com.g2rain.basis.enums.FileSource;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.model.Result;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.dto.ImageGenerationRequest;
import com.g2rain.model.nexus.vo.ImageGenerationResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * 能力工具：按文字描述生成图片，写入工作区并把 IMAGE 附件挂到本轮答复。
 *
 * @author alpha
 * @since 2026/12/17
 */
@Component
public class MediaImageGenerateCapability implements Capability {

    /**
     * 入参：画面描述。
     */
    private static final String ARG_PROMPT = "prompt";

    /**
     * 入参：可选尺寸。
     */
    private static final String ARG_SIZE = "size";

    /**
     * 入参：本会话参考图片文件 ID。
     */
    private static final String ARG_IMAGE_FILE_IDS = "imageFileIds";

    /**
     * 按地址导入时的缺省文件名。
     */
    private static final String DEFAULT_NAME = "generated.png";

    /**
     * 文件库。
     */
    private final FileObjectClient files;

    /**
     * 模型网关。
     */
    private final ModelGateway modelGateway;

    /**
     * 每轮张数上限。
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
     * @param files        文件库客户端
     * @param modelGateway 模型网关
     * @param properties   运行时配置
     * @param media        媒体支持
     */
    public MediaImageGenerateCapability(FileObjectClient files, ModelGateway modelGateway,
                                        RuntimeProperties properties, TurnMediaSupport media) {
        this.files = files;
        this.modelGateway = modelGateway;
        this.properties = properties;
        this.media = media;
        this.spec = new CapabilitySpec(
            "builtin_media_image",
            "生成图片",
            "根据文字描述生成图片。生成结果先进工作区，用于业务前须先转存。",
            inputSchema(),
            false,
            ToolKind.SESSION,
            "按描述生成图片",
            "写清画面内容；可选 size。本轮张数有上限。要以会话中的图片为参考时传 imageFileIds。");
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
        String size = optionalString(arguments.get(ARG_SIZE));
        int max = properties.getMedia().getImageMaxPerTurn();
        // 本轮已挂上的图片张数达到上限：按工具失败返回，不调 nexus
        if (countImages(call.context().replyAttachments()) >= max) {
            return CapabilityResult.failure("本轮生成图片已达上限", "本轮不要再生成图片");
        }
        try {
            ImageGenerationRequest request = new ImageGenerationRequest();
            request.setPrompt(prompt);
            if (Objects.nonNull(size)) {
                request.setSize(size);
            }
            // 有参考图文件 ID：逐个收成 data URL 交给 nexus
            List<String> images = media.referenceImages(arguments.get(ARG_IMAGE_FILE_IDS), call.context());
            if (Collections.isNotEmpty(images)) {
                request.setImages(images);
            }
            ImageGenerationResponse response = modelGateway.generateImage(request);
            List<ImageGenerationResponse.ImageData> data = response.getData();
            if (Collections.isEmpty(data)) {
                return CapabilityResult.failure("没有得到图片", "换个描述再试一次");
            }
            List<Long> fileIds = new ArrayList<>();
            for (ImageGenerationResponse.ImageData image : data) {
                // 再生成会超过上限则停，已入库的保留
                if (countImages(call.context().replyAttachments()) >= max) {
                    break;
                }
                FileObjectVo stored = store(image);
                call.context().attach(new Attachment(AttachmentType.IMAGE, stored.getName(), "", stored.getId()));
                fileIds.add(stored.getId());
            }
            if (fileIds.isEmpty()) {
                return CapabilityResult.failure("没有得到图片", "换个描述再试一次");
            }
            String ids = String.join(",", fileIds.stream().map(String::valueOf).toList());
            return CapabilityResult.success(ReactPrompt.MEDIA_IMAGE_GENERATED.formatted(ids));
        } catch (BusinessException ex) {
            return CapabilityResult.failure(ex.getMessage(), ReactPrompt.MEDIA_FAILURE_NEXT);
        } catch (IllegalArgumentException | IOException ex) {
            return CapabilityResult.failure("图片入库失败", ReactPrompt.MEDIA_FAILURE_NEXT);
        }
    }

    /**
     * 有 url 走 import；有 b64_json 解码后 upload；来源均为 GENERATED。
     *
     * @param image 单张结果
     * @return 文件库记录
     */
    private FileObjectVo store(ImageGenerationResponse.ImageData image) throws IOException {
        if (Strings.isNotBlank(image.getUrl())) {
            FileImportDto dto = new FileImportDto();
            dto.setUrl(image.getUrl().trim());
            dto.setName(DEFAULT_NAME);
            dto.setSource(FileSource.GENERATED.name());
            Result<FileObjectVo> result = files.importFromUrl(dto);
            return requireFile(result);
        }
        if (Strings.isNotBlank(image.getB64Json())) {
            byte[] bytes = Base64.getDecoder().decode(image.getB64Json().trim());
            MultipartFile file = new BytesMultipartFile(DEFAULT_NAME, "image/png", bytes);
            Result<FileObjectVo> result = files.upload(file, FileSource.GENERATED.name(), null, null, null);
            return requireFile(result);
        }
        throw new IllegalArgumentException("empty image data");
    }

    /**
     * @param result 文件库响应
     * @return 非空文件
     */
    private static FileObjectVo requireFile(@Nullable Result<FileObjectVo> result) {
        if (Objects.isNull(result) || result.getStatus() != Result.STATUS_SUCCESS) {
            throw new IllegalArgumentException("file store failed");
        }
        return result.getData();
    }

    /**
     * 本轮答复上已有的 IMAGE 张数。
     *
     * @param attachments 本轮附件
     * @return 张数
     */
    private static int countImages(List<Attachment> attachments) {
        int count = 0;
        for (Attachment attachment : attachments) {
            if (attachment.type() == AttachmentType.IMAGE) {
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
     * 入参 Schema：prompt 必填，size、imageFileIds 可选。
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
        ObjectNode size = properties.putObject(ARG_SIZE);
        size.put("type", "string");
        size.put("description", "输出尺寸，如 1024x1024");
        ObjectNode imageFileIds = properties.putObject(ARG_IMAGE_FILE_IDS);
        imageFileIds.put("type", "array");
        imageFileIds.put("description", "本会话中作为参考的图片文件 ID");
        imageFileIds.putObject("items").put("type", "integer");
        schema.putArray("required").add(ARG_PROMPT);
        return schema;
    }

    /**
     * 内存字节转 {@link MultipartFile}，供 basis upload。
     */
    private record BytesMultipartFile(String name, String contentType, byte[] content) implements MultipartFile {

        @Override
        public String getName() {
            return "file";
        }

        @Override
        public String getOriginalFilename() {
            return name;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public boolean isEmpty() {
            return content.length == 0;
        }

        @Override
        public long getSize() {
            return content.length;
        }

        @Override
        public byte[] getBytes() {
            return content;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public void transferTo(File dest) {
            throw new UnsupportedOperationException("transferTo");
        }
    }
}
