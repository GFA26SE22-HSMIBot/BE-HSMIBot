package com.hsmibot.media.service;

import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.ByteArrayInputStream;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MediaUploadRecoveryTest {
    @Test
    void retryPendingSkipsDatabasePollWhenSchedulingDisabled() {
        var jdbc = mock(JdbcTemplate.class);
        var readiness = new MediaUploadReadiness();
        readiness.markReady();
        var recovery = new MediaUploadRecovery(jdbc, mock(MediaStorage.class),
                mock(MediaStorageOperationTransitions.class), mock(MediaUploadFinalizer.class),
                mock(MediaUploadAdmission.class), readiness, new MediaOperationLock(),
                mock(PlatformTransactionManager.class));
        recovery.setScheduledEnabled(false);

        recovery.retryPending();

        verifyNoInteractions(jdbc);
    }

    @Test
    void retryPendingDefersDeleteWhileDownloadStreamActiveAndFinalizesOnceClosed() throws Exception {
        long mediaId = 9L;
        UUID opId = UUID.fromString("00000000-0000-0000-0000-000000000011");
        UUID attemptToken = UUID.fromString("00000000-0000-0000-0000-000000000022");
        UUID stagingToken = UUID.fromString("00000000-0000-0000-0000-000000000033");
        String key = "media/house-3/robot-7/event-11/media-9/photo.png";
        String sha = "a".repeat(64);
        var expected = new MediaStorage.DeleteEvidence(
                new MediaStorage.StoredObject(key, "image/png", 2L, sha),
                10L, 20L, "dev-1");

        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("media_id")).thenReturn(mediaId);
        when(rs.getObject("operation_id", UUID.class)).thenReturn(opId);
        when(rs.getLong("generation")).thenReturn(1L);
        when(rs.getObject("attempt_token", UUID.class)).thenReturn(attemptToken);
        when(rs.getObject("staging_token", UUID.class)).thenReturn(stagingToken);
        when(rs.getString("operation_type")).thenReturn("DELETE");
        when(rs.getString("object_key")).thenReturn(key);
        when(rs.getString("status")).thenReturn("DELETE_PREPARED");
        when(rs.getObject("expected_size")).thenReturn(2L);
        when(rs.getLong("expected_size")).thenReturn(2L);
        when(rs.getString("expected_sha256")).thenReturn(sha);
        when(rs.getString("content_type")).thenReturn("image/png");
        when(rs.getObject("device_id")).thenReturn(10L);
        when(rs.getLong("device_id")).thenReturn(10L);
        when(rs.getObject("inode")).thenReturn(20L);
        when(rs.getLong("inode")).thenReturn(20L);
        when(rs.getString("mount_identity")).thenReturn("dev-1");

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any()))
                .thenAnswer(inv -> List.of(inv.<RowMapper<Object>>getArgument(1).mapRow(rs, 0)));
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), eq(opId), eq(mediaId)))
                .thenAnswer(inv -> List.of(inv.<RowMapper<Object>>getArgument(1).mapRow(rs, 0)));

        MediaStorage storage = mock(MediaStorage.class);
        when(storage.exists(key)).thenReturn(true, false);
        when(storage.inspectForDelete(key, "image/png")).thenReturn(expected);

        MediaStorageOperationTransitions transitions = mock(MediaStorageOperationTransitions.class);
        when(transitions.finalizeDelete(eq(mediaId), eq(opId), eq(1L), eq(attemptToken), eq(expected), any()))
                .thenReturn(true);

        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(i -> new SimpleTransactionStatus());

        var readiness = new MediaUploadReadiness();
        readiness.markReady();
        var operationLock = new MediaOperationLock();
        var recovery = new MediaUploadRecovery(jdbc, storage, transitions,
                mock(MediaUploadFinalizer.class), mock(MediaUploadAdmission.class),
                readiness, operationLock, manager);

        try (var activeStream = operationLock.withLock(mediaId,
                () -> operationLock.guardStream(mediaId, new ByteArrayInputStream(new byte[]{1, 2})))) {
            recovery.retryPending();
            verify(storage, never()).delete(anyString());
            verify(transitions, never()).finalizeDelete(anyLong(), any(), anyLong(), any(), any(), any());
        }

        recovery.retryPending();
        verify(storage).delete(key);
        verify(transitions).finalizeDelete(eq(mediaId), eq(opId), eq(1L), eq(attemptToken), eq(expected), any());
    }
}
