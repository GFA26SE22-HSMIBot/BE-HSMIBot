package com.hsmibot.media;

import com.hsmibot.media.service.LocalMediaStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Run only with MEDIA_ENOSPC_TEST_ROOT on a dedicated, disposable, size-limited ext4 mount. */
@EnabledIfEnvironmentVariable(named="MEDIA_ENOSPC_TEST_ROOT", matches=".+")
class LocalMediaExt4EnospcTest {
    @Test void realDiskFullDuringStagingLeavesNoCanonicalObjectAndCanRetry() throws Exception {
        String configured=System.getenv("MEDIA_ENOSPC_TEST_ROOT");
        assertThat(configured).as("dedicated limited ext4 mount required").isNotBlank();
        Path mount=Path.of(configured).toRealPath();
        assertThat(Files.getFileStore(mount).type()).isEqualTo("ext4");
        assertThat(Files.getFileStore(mount).getTotalSpace()).isLessThan(128L*1024*1024);
        Path root=mount.resolve("media-"+UUID.randomUUID()), filler=mount.resolve("filler-"+UUID.randomUUID());
        var storage=new LocalMediaStorage(root.toString(),"",1048576,2097152,0,false,1,"LOCAL_VPS");
        var init=LocalMediaStorage.class.getDeclaredMethod("initialize");init.setAccessible(true);init.invoke(storage);
        var close=LocalMediaStorage.class.getDeclaredMethod("releaseInstanceLock");close.setAccessible(true);
        String token=UUID.randomUUID().toString();
        try {
            var full=new java.util.concurrent.atomic.AtomicReference<IOException>();
            InputStream fillAfterReservation=new InputStream() {
                boolean first=true;
                @Override public int read(){throw new UnsupportedOperationException();}
                @Override public int read(byte[] buffer,int offset,int length) throws IOException {
                    if(!first)return -1;first=false;
                    byte[] block=new byte[65536];
                    try(var out=Files.newOutputStream(filler,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
                        while(true)out.write(block);
                    } catch(IOException failure) { full.set(failure); }
                    java.util.Arrays.fill(buffer,offset,offset+length,(byte)7);
                    return length;
                }
            };
            assertThatThrownBy(()->storage.stage(token,fillAfterReservation,65536))
                    .isInstanceOf(IOException.class).hasMessageContaining("No space left on device");
            assertThat(full.get()).isNotNull().hasMessageContaining("No space left on device");
            assertThat(storage.exists("object")).isFalse();
            assertThat(Files.exists(root.resolve(".staging").resolve(token+".part"))).isTrue();
            Files.delete(filler);
            storage.cleanup(token);storage.cleanup(token);
            assertThat(Files.exists(root.resolve(".staging").resolve(token+".part"))).isFalse();
            byte[] retry={1,2,3};String next=UUID.randomUUID().toString();
            var staged=storage.stage(next,new java.io.ByteArrayInputStream(retry),retry.length);
            var object=storage.publish("object","image/jpeg",staged);storage.cleanup(next);
            assertThat(object.size()).isEqualTo(retry.length);
            try(var input=storage.open("object")){assertThat(input.readAllBytes()).containsExactly(retry);}
        } finally {
            Files.deleteIfExists(filler);
            close.invoke(storage);
        }
    }
}
