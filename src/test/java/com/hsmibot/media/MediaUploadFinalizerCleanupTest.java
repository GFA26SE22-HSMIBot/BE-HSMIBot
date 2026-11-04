package com.hsmibot.media;

import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import com.hsmibot.media.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaUploadFinalizerCleanupTest {
    private final MediaStorage storage=mock(MediaStorage.class);
    private final MediaStorageOperationTransitions transitions=mock(MediaStorageOperationTransitions.class);
    private final MediaUploadFinalizer finalizer=new MediaUploadFinalizer(new MediaOperationLock(),storage,transitions,
            new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:h2:mem:finalizer_cleanup;DB_CLOSE_DELAY=-1","sa","")));
    private final UUID operation=UUID.randomUUID(), token=UUID.randomUUID(), staging=UUID.randomUUID();
    private final MediaStorage.StagedObject staged=new MediaStorage.StagedObject(staging.toString(),3,"a".repeat(64));
    private final MediaStorage.StoredObject stored=new MediaStorage.StoredObject("media/1","image/jpeg",3,"a".repeat(64));
    private final LocalDateTime now=LocalDateTime.now();

    private void prepare() throws IOException {
        when(transitions.uploadPublishable(anyLong(),any(),anyLong(),any(),anyString(),anyString(),any())).thenReturn(true);
        when(storage.publish("media/1","image/jpeg",staged)).thenReturn(stored);
        when(storage.inspect("media/1","image/jpeg")).thenReturn(stored);
    }
    private boolean run() throws IOException {return finalizer.publishAndFinalize(1,operation,1,token,"media/1","image/jpeg",staged,now);}

    @Test void cleanupRunsOnlyAfterSuccessfulCommit() throws Exception {
        prepare();when(transitions.finalizeUpload(anyLong(),any(),anyLong(),any(),any(),any())).thenReturn(true);
        doAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return null;}).when(storage).cleanup(staging.toString());
        assertThat(run()).isTrue();verify(storage).cleanup(staging.toString());
    }
    @Test void falseOrExceptionLeavesStagingUntouched() throws Exception {
        prepare();when(transitions.finalizeUpload(anyLong(),any(),anyLong(),any(),any(),any())).thenReturn(false).thenThrow(new IllegalStateException("db failure"));
        assertThat(run()).isFalse();assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class);
        verify(storage,never()).cleanup(anyString());
    }
    @Test void publishExceptionLeavesStagingUntouched() throws Exception {
        prepare();when(storage.publish("media/1","image/jpeg",staged)).thenThrow(new IOException("publish failed"));
        assertThatThrownBy(this::run).isInstanceOf(IOException.class);verify(storage,never()).cleanup(anyString());
        verify(transitions,never()).finalizeUpload(anyLong(),any(),anyLong(),any(),any(),any());
    }
    @Test void cleanupFailureDoesNotMisreportCommittedPublication() throws Exception {
        prepare();when(transitions.finalizeUpload(anyLong(),any(),anyLong(),any(),any(),any())).thenReturn(true);
        doThrow(new IOException("cleanup failed")).when(storage).cleanup(staging.toString());
        assertThat(run()).isTrue();verify(storage).cleanup(staging.toString());
    }
    @Test void unknownCommitOutcomeDoesNotCleanStaging() throws Exception {
        prepare();when(transitions.finalizeUpload(anyLong(),any(),anyLong(),any(),any(),any())).thenReturn(true);
        var ds=new DriverManagerDataSource("jdbc:h2:mem:unknown_commit;DB_CLOSE_DELAY=-1","sa","");
        var transactionManager=new DataSourceTransactionManager(ds){
            private int commits;
            @Override protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status){
                super.doCommit(status);
                if(++commits==2)throw new org.springframework.transaction.TransactionSystemException("simulated lost commit acknowledgement");
            }
        };
        var uncertain=new MediaUploadFinalizer(new MediaOperationLock(),storage,transitions,transactionManager);
        assertThatThrownBy(()->uncertain.publishAndFinalize(1,operation,1,token,"media/1","image/jpeg",staged,now))
                .isInstanceOf(org.springframework.transaction.TransactionSystemException.class);
        verify(storage,never()).cleanup(anyString());
    }

    @Test void ownershipRevokedAfterPublishPreventsFinalizationAndCleanup() throws Exception {
        prepare();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        Runnable ownershipGuard = () -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            if (calls.incrementAndGet() == 2) throw new IllegalStateException("ownership changed");
        };
        assertThatThrownBy(() -> finalizer.publishAndFinalize(1, operation, 1, token, "media/1", "image/jpeg", staged, now, ownershipGuard))
                .isInstanceOf(IllegalStateException.class).hasMessage("ownership changed");
        verify(storage).publish("media/1", "image/jpeg", staged);
        verify(transitions, never()).finalizeUpload(anyLong(), any(), anyLong(), any(), any(), any());
        verify(storage, never()).cleanup(anyString());
    }

    @Test void canonicalEvidenceMismatchPreventsFinalizationAndCleanup() throws Exception {
        prepare();
        when(storage.inspect("media/1", "image/jpeg"))
                .thenReturn(new MediaStorage.StoredObject("media/1", "image/jpeg", 3, "b".repeat(64)));
        assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class)
                .hasMessage("Canonical object evidence does not match");
        verify(transitions, never()).finalizeUpload(anyLong(), any(), anyLong(), any(), any(), any());
        verify(storage, never()).cleanup(anyString());
    }
}
