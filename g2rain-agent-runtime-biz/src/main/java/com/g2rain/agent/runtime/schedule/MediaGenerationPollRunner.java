package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.MediaGenerationDao;
import com.g2rain.agent.runtime.dao.po.MediaGenerationPo;
import com.g2rain.agent.runtime.dto.MediaGenerationSelectDto;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.basis.dto.FileImportDto;
import com.g2rain.basis.enums.FileSource;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.model.Result;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.utils.Strings;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import com.g2rain.model.nexus.vo.VideoGenerationResponse;
import com.g2rain.mybatis.pagination.PageContext;
import com.g2rain.mybatis.pagination.model.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 后台轮询 {@code media_generation} 中 {@code GENERATING} 的视频任务：完成则入库，失败或超时标失败。
 * <p>
 * 只更新生成记录，不碰消息与会话状态。
 * </p>
 *
 * @author alpha
 * @since 2026/12/17
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaGenerationPollRunner {

    /**
     * 完成后的缺省文件名。
     */
    private static final String DEFAULT_VIDEO_NAME = "generated.mp4";

    /**
     * nexus 完成状态。
     */
    private static final String STATUS_COMPLETED = "completed";

    /**
     * nexus 失败状态。
     */
    private static final String STATUS_FAILED = "failed";

    /**
     * 生成记录（无隔离扫批）。
     */
    private final MediaGenerationDao mediaGenerationDao;

    /**
     * 模型网关：查视频任务。
     */
    private final ModelGateway modelGateway;

    /**
     * 文件库：按地址导入完成视频。
     */
    private final FileObjectClient files;

    /**
     * 按机构与用户组装身份。
     */
    private final OwnerContextResolver owners;

    /**
     * 批量大小等配置。
     */
    private final RuntimeProperties properties;

    /**
     * 取一批 {@code GENERATING} 记录并逐条处理；单条失败只记 warn。
     */
    public void poll() {
        MediaGenerationSelectDto select = new MediaGenerationSelectDto();
        select.setStatus(AttachmentStatus.GENERATING.name());
        select.setSorts(List.of("deadline,asc", "id,asc"));
        int batchSize = properties.getMedia().getPollBatchSize();
        Page<MediaGenerationPo> page = PageContext.of(1, batchSize, false, () ->
            mediaGenerationDao.selectListWithoutIsolation(select));
        List<MediaGenerationPo> rows = page.getResult();
        if (Collections.isEmpty(rows)) {
            return;
        }
        LocalDateTime now = Moments.now();
        for (MediaGenerationPo row : rows) {
            try {
                processOne(row, now);
            } catch (RuntimeException ex) {
                log.warn("media generation poll failed, id={}, providerTaskId={}",
                    row.getId(), row.getProviderTaskId(), ex);
            }
        }
    }

    /**
     * 处理单条：超时标失败；否则查 nexus，完成则 import；入库失败保持 GENERATING 待下次重试。
     *
     * @param row 生成记录
     * @param now 当前时间
     */
    private void processOne(MediaGenerationPo row, LocalDateTime now) {
        // 已过截止时间：不再问 nexus，直接失败
        if (Objects.nonNull(row.getDeadline()) && !row.getDeadline().isAfter(now)) {
            markFailed(row, RuntimeErrorCode.MEDIA_GENERATION_TIMEOUT.code());
            return;
        }
        PrincipalContext owner = owners.resolve(row.getOrganId(), row.getUserId(), row.getTraceId());
        PrincipalContextHolder.runWith(owner, () -> {
            VideoGenerationResponse response = modelGateway.queryVideo(row.getProviderTaskId());
            String status = response.getStatus();
            if (STATUS_COMPLETED.equalsIgnoreCase(status)) {
                if (Strings.isBlank(response.getUrl())) {
                    markFailed(row, RuntimeErrorCode.MEDIA_GENERATION_FAILED.code());
                    return;
                }
                FileImportDto dto = new FileImportDto();
                dto.setUrl(response.getUrl().trim());
                dto.setName(DEFAULT_VIDEO_NAME);
                dto.setSource(FileSource.GENERATED.name());
                Result<FileObjectVo> result = files.importFromUrl(dto);
                // 入库失败保持 GENERATING，等下次轮询重试；到截止仍未成功由超时逻辑收口
                if (Objects.isNull(result) || result.getStatus() != Result.STATUS_SUCCESS || Objects.isNull(result.getData().getId())) {
                    log.warn("media generation import failed, keep GENERATING, id={}, providerTaskId={}",
                        row.getId(), row.getProviderTaskId());
                    return;
                }
                markReady(row, result.getData().getId());
                return;
            }
            if (STATUS_FAILED.equalsIgnoreCase(status)) {
                markFailed(row, RuntimeErrorCode.MEDIA_GENERATION_FAILED.code());
            }
            // queued / in_progress：保持 GENERATING，等下次轮询
        });
    }

    /**
     * 更新为已完成并写入文件 ID。
     *
     * @param row    原记录
     * @param fileId 文件库 ID
     */
    private void markReady(MediaGenerationPo row, Long fileId) {
        MediaGenerationPo update = new MediaGenerationPo();
        update.setId(row.getId());
        update.setStatus(AttachmentStatus.READY.name());
        update.setFileId(fileId);
        update.setUpdateTime(Moments.now());
        mediaGenerationDao.updateWithoutIsolation(update);
    }

    /**
     * 更新为失败并写入错误码。
     *
     * @param row       原记录
     * @param errorCode 错误码
     */
    private void markFailed(MediaGenerationPo row, String errorCode) {
        MediaGenerationPo update = new MediaGenerationPo();
        update.setId(row.getId());
        update.setStatus(AttachmentStatus.FAILED.name());
        update.setErrorCode(errorCode);
        update.setUpdateTime(Moments.now());
        mediaGenerationDao.updateWithoutIsolation(update);
    }
}
