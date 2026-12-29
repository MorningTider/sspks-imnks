package com.morningtider.spk.signing.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.signing.dto.SigningDto.MasterKeySource;
import com.morningtider.spk.signing.exception.SigningException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** 使用临时目录验证重新加载、权限检查、部署优先级与链接拒绝。 */
class SigningKeyFileTest {

    @TempDir
    Path temp;

    private SigningKeys instance(Path database) {
        SigningKeys keys = SigningKeys.offline("");
        ReflectionTestUtils.setField(keys,
            "databaseUrl",
            "jdbc:sqlite:" + database);
        return keys;
    }

    @Test
    void restartAndExplicitConfigurationNeverReplaceTheKey() throws Exception {
        Path db = Files.createFile(temp.toRealPath().resolve("platform.db"));
        SigningKeys first = instance(db);
        first.generateMasterKey();
        Path file = SigningKeyFile.managed("jdbc:sqlite:" + db);
        String original = Files.readString(file);
        SigningKeys.Generated issuer = first.create("operator");
        SigningKeys restarted = instance(db);
        assertEquals(MasterKeySource.MANAGED, restarted.source());
        byte[] proof = restarted.sign(issuer.certificate(),
            issuer.sealed(),
            issuer.certificate().der());
        assertTrue(restarted.verify(restarted.certificate(issuer.certificate()),
                issuer.certificate().der(),
                proof));
        assertThrows(SigningException.class, restarted::generateMasterKey);
        ReflectionTestUtils.setField(restarted,
            "explicitFile",
            file.toString());
        assertEquals(MasterKeySource.FILE, restarted.source());
        ReflectionTestUtils.setField(restarted,
            "explicitFile",
            file.resolveSibling("missing").toString());
        assertEquals(MasterKeySource.INVALID, restarted.source());
        ReflectionTestUtils.setField(restarted, "masterKey", "A".repeat(64));
        assertEquals(MasterKeySource.ENVIRONMENT, restarted.source());
        ReflectionTestUtils.setField(restarted, "masterKey", " ");
        assertEquals(MasterKeySource.INVALID, restarted.source());
        assertThrows(SigningException.class, restarted::generateMasterKey);
        assertTrue(original.equals(Files.readString(file)));
    }

    @Test
    void refusesSymlinksHardLinksWrongModesAndTruncatedFiles() throws IOException {
        Path data = temp.toRealPath();
        Path db = Files.createFile(data.resolve("platform.db"));
        Path file = SigningKeyFile.managed("jdbc:sqlite:" + db);
        Path elsewhere = Files.createDirectory(data.resolve("outside"));
        Path link = Files.createSymbolicLink(file.getParent(), elsewhere);
        SigningKeys keys = instance(db);
        assertThrows(SigningException.class, keys::generateMasterKey);
        assertFalse(Files.exists(elsewhere.resolve("master.key")));
        Files.delete(link);
        keys.generateMasterKey();
        Path copy = Files.createLink(data.resolve("alias"), file);
        assertEquals(MasterKeySource.INVALID, keys.source());
        Files.delete(copy);
        Files.setPosixFilePermissions(file,
            PosixFilePermissions.fromString("rw-r-----"));
        assertEquals(MasterKeySource.INVALID, keys.source());
        Files.setPosixFilePermissions(file,
            PosixFilePermissions.fromString("rw-------"));
        Files.setPosixFilePermissions(file.getParent(),
            PosixFilePermissions.fromString("rwxr-x---"));
        assertEquals(MasterKeySource.INVALID, keys.source());
        Files.setPosixFilePermissions(file.getParent(),
            PosixFilePermissions.fromString("rwx------"));
        Files.move(file, copy);
        Files.createSymbolicLink(file, copy);
        assertEquals(MasterKeySource.INVALID, keys.source());
        assertThrows(SigningException.class, keys::generateMasterKey);
        Files.delete(file);
        Files.move(copy, file);
        Files.writeString(file, "abc");
        assertEquals(MasterKeySource.INVALID, keys.source());
        assertThrows(SigningException.class, keys::generateMasterKey);
        assertEquals(3, Files.size(file));
        assertThrows(IOException.class, () ->
            SigningKeyFile.managed("jdbc:sqlite::memory:"));
    }
}
