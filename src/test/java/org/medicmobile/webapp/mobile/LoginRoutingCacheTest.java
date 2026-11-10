package org.medicmobile.webapp.mobile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.rules.TemporaryFolder;
import org.robolectric.RobolectricTestRunner;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class LoginRoutingCacheTest {
	@Rule public TemporaryFolder temporary = new TemporaryFolder();

	@Test public void persistsValidatedDocumentEndpointAndEtagAcrossRestart() throws Exception {
		File path = new File(temporary.getRoot(), "routing");
		LoginRoutingCache cache = new LoginRoutingCache(path);
		assertNull(cache.read());
		cache.write(LoginRoutingFetcherTest.document());
		LoginRoutingFetcher.Document restored = new LoginRoutingCache(path).read();
		assertEquals(LoginRoutingFetcherTest.ENDPOINT, restored.endpoint);
		assertEquals("\"v1\"", restored.etag);
		assertEquals("cote", restored.routing.resolve("+2250701234567").id);
	}

	@Test public void corruptionAndWrongFieldTypesAreErrors() throws Exception {
		File path = temporary.newFile();
		for (String content : new String[]{"{", "{}", "{\"endpoint\":7,\"document\":{},\"etag\":false}",
			"{\"endpoint\":\"https://example.com\",\"document\":\"{}\",\"etag\":null}"}) {
			Files.write(path.toPath(), content.getBytes(StandardCharsets.UTF_8));
			assertThrows(IOException.class, () -> new LoginRoutingCache(path).read());
		}
	}

	@Test public void interruptedAndFailedWritesPreservePreviousRecord() throws Exception {
		File path = new File(temporary.getRoot(), "routing");
		LoginRoutingCache cache = new LoginRoutingCache(path);
		cache.write(LoginRoutingFetcherTest.document());
		File pending = new File(path.getPath() + ".tmp");
		Files.write(pending.toPath(), "interrupted partial JSON".getBytes(StandardCharsets.UTF_8));
		assertEquals("\"v1\"", new LoginRoutingCache(path).read().etag);
		assertTrue(pending.delete());
		assertTrue(pending.mkdir());
		assertThrows(IOException.class, () -> cache.write(LoginRoutingFetcherTest.document()));
		assertEquals("\"v1\"", new LoginRoutingCache(path).read().etag);
	}

	@Test public void failedRenameIsReported() throws Exception {
		File path = temporary.newFolder();
		Files.write(new File(path, "child").toPath(), "prevents replacement".getBytes(StandardCharsets.UTF_8));
		assertThrows(IOException.class, () -> new LoginRoutingCache(path).write(LoginRoutingFetcherTest.document()));
		assertTrue(new File(path, "child").exists());
	}
}
