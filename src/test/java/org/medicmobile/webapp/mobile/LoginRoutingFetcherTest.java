package org.medicmobile.webapp.mobile;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class LoginRoutingFetcherTest {
	static final String ENDPOINT = "https://routing.example/table.json";
	final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
	final ExecutorService network = Executors.newSingleThreadExecutor();
	final AtomicLong time = new AtomicLong();

	static String fixture() throws IOException {
		return new String(Files.readAllBytes(Paths.get("src/test/resources/fairvoice-login-routing-v1.json")), StandardCharsets.UTF_8);
	}

	static LoginRoutingFetcher.Document document() throws IOException {
		return new LoginRoutingFetcher.Document(ENDPOINT, fixture(), "\"v1\"");
	}

	static class Response implements LoginRoutingFetcher.Response {
		int status = 200;
		String type = "application/json; charset=utf-8";
		String etag = "\"v2\"";
		InputStream input;
		boolean closed;
		Response(String body) { input = new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)); }
		@Override public int status() throws IOException { return status; }
		@Override public String contentType() { return type; }
		@Override public String etag() { return etag; }
		@Override public InputStream body() { return input; }
		@Override public void close() { closed = true; }
	}

	LoginRoutingFetcher fetcher(LoginRoutingFetcher.Transport transport) {
		return new LoginRoutingFetcher(transport, timer, time::get, network);
	}

	@After public void shutdown() { timer.shutdownNow(); network.shutdownNow(); }

	@Test public void validates200AndSendsOnlyMatchingValidator() throws Exception {
		Response response = new Response(fixture());
		LoginRoutingFetcher fetcher = fetcher((url, tag) -> {
			assertEquals(ENDPOINT, url);
			assertEquals("\"v1\"", tag);
			return response;
		});
		LoginRoutingFetcher.Document result = fetcher.fetch(ENDPOINT, document());
		assertEquals("\"v2\"", result.etag);
		assertEquals("staging", result.routing.resolve("+33612345678").id);
		assertTrue(response.closed);
	}

	@Test public void accepts304OnlyWithMatchingValidDocument() throws Exception {
		Response response = new Response("");
		response.status = 304;
		LoginRoutingFetcher fetcher = fetcher((url, tag) -> response);
		LoginRoutingFetcher.Document cached = document();
		assertSame(cached, fetcher.fetch(ENDPOINT, cached));
		assertThrows(IOException.class, () -> fetcher.fetch(ENDPOINT, null));
		assertThrows(IOException.class, () -> fetcher.fetch("https://other.example/table", cached));
	}

	@Test public void endpointChangeDoesNotSendOldEtag() throws Exception {
		LoginRoutingFetcher fetcher = fetcher((url, tag) -> {
			assertNull(tag);
			return new Response(fixture());
		});
		assertEquals("https://other.example/table", fetcher.fetch("https://other.example/table", document()).endpoint);
	}

	@Test public void rejectsRedirectsErrorsContentTypesAndInvalidJson() throws Exception {
		for (int status : new int[]{301, 302, 307, 308, 401, 404, 500}) {
			Response response = new Response(fixture());
			response.status = status;
			assertThrows(IOException.class, () -> fetcher((url, tag) -> response).fetch(ENDPOINT, null));
			assertTrue(response.closed);
		}
		for (String type : new String[]{null, "text/html", "application/jsonp", "text/plain"}) {
			Response response = new Response(fixture());
			response.type = type;
			assertThrows(IOException.class, () -> fetcher((url, tag) -> response).fetch(ENDPOINT, null));
		}
		assertThrows(IllegalArgumentException.class,
			() -> fetcher((url, tag) -> new Response("{}")).fetch(ENDPOINT, null));
	}

	@Test public void limitsActualBytesWithoutTrustingContentLength() throws Exception {
		String padded = fixture() + " ".repeat(LoginRoutingFetcher.MAX_BYTES);
		assertThrows(IOException.class, () -> fetcher((url, tag) -> new Response(padded)).fetch(ENDPOINT, null));
		// Neither missing nor dishonest Content-Length is consulted by the reader.
		assertNotNull(fetcher((url, tag) -> new Response(fixture())).fetch(ENDPOINT, null));
	}

	@Test public void slowTricklingBodyCannotExtendOverallDeadline() throws Exception {
		Response response = new Response(fixture());
		response.input = new ByteArrayInputStream(fixture().getBytes(StandardCharsets.UTF_8)) {
			@Override public synchronized int read(byte[] bytes, int offset, int length) {
				time.addAndGet(1000);
				return super.read(bytes, offset, 1);
			}
		};
		assertThrows(IOException.class, () -> fetcher((url, tag) -> response).fetch(ENDPOINT, null));
		assertTrue(response.closed);
	}

	@Test public void reportsConnectionTlsAndReadFailures() throws Exception {
		for (IOException failure : new IOException[]{new java.net.UnknownHostException(),
			new javax.net.ssl.SSLHandshakeException("test"), new java.net.SocketTimeoutException()}) {
			assertThrows(IOException.class, () -> fetcher((url, tag) -> { throw failure; }).fetch(ENDPOINT, null));
		}
		Response response = new Response("");
		response.input = new InputStream() {
			@Override public int read() throws IOException { throw new IOException("broken body"); }
		};
		assertThrows(IOException.class, () -> fetcher((url, tag) -> response).fetch(ENDPOINT, null));
		assertTrue(response.closed);
	}

	@Test public void rejectsUnsafeEndpointsBeforeTransport() {
		for (String endpoint : new String[]{"http://example.com/table", "https://u:p@example.com/table",
			"https://example.com/table#fragment", "not a url"}) {
			assertThrows(IllegalArgumentException.class,
				() -> fetcher((url, tag) -> { fail("Transport called"); return null; }).fetch(endpoint, null));
		}
	}
	@Test public void productionConnectionDisablesRedirectsCachesAndAmbientHeaders() throws Exception {
		javax.net.ssl.HttpsURLConnection connection = new javax.net.ssl.HttpsURLConnection(new java.net.URL(ENDPOINT)) {
			@Override public void connect() { fail("Must not connect before deadline is installed"); }
			@Override public void disconnect() { }
			@Override public boolean usingProxy() { return false; }
			@Override public String getCipherSuite() { return null; }
			@Override public java.security.cert.Certificate[] getLocalCertificates() { return new java.security.cert.Certificate[0]; }
			@Override public java.security.cert.Certificate[] getServerCertificates() { return new java.security.cert.Certificate[0]; }
		};
		javax.net.ssl.SSLSocketFactory tls = connection.getSSLSocketFactory();
		javax.net.ssl.HostnameVerifier verifier = connection.getHostnameVerifier();
		try (LoginRoutingFetcher.Response response = LoginRoutingFetcher.prepareHttps(connection, "\"v1\"")) {
			assertNotNull(response);
			assertEquals("GET", connection.getRequestMethod());
			assertFalse(connection.getInstanceFollowRedirects());
			assertFalse(connection.getUseCaches());
			assertEquals(15000, connection.getConnectTimeout());
			assertEquals(15000, connection.getReadTimeout());
			assertEquals("application/json", connection.getRequestProperty("Accept"));
			assertEquals("", connection.getRequestProperty("Cookie"));
			assertEquals("", connection.getRequestProperty("Authorization"));
			assertEquals("\"v1\"", connection.getRequestProperty("If-None-Match"));
			assertSame(tls, connection.getSSLSocketFactory());
			assertSame(verifier, connection.getHostnameVerifier());
		}
	}

	@Test public void rejectsMalformedUtf8AndUnsafeEtag() throws Exception {
		Response response = new Response(fixture());
		response.input = new ByteArrayInputStream(new byte[]{(byte) 0xc3, (byte) 0x28});
		assertThrows(IOException.class, () -> fetcher((url, tag) -> response).fetch(ENDPOINT, null));
		Response invalidEtag = new Response(fixture());
		invalidEtag.etag = "v1\r\nInjected: header";
		assertThrows(IllegalArgumentException.class, () -> fetcher((url, tag) -> invalidEtag).fetch(ENDPOINT, null));
	}

	@Test public void blockedIoCannotHoldCallerPastOverallDeadline() throws Exception {
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		Response response = new Response(fixture()) {
			@Override public int status() {
				boolean released = false;
				while (!released) {
					try { release.await(); released = true; }
					catch (InterruptedException exception) { released = false; }
				}
				return 200;
			}
		};
		long start = System.nanoTime();
		try {
			assertThrows(IOException.class, () -> fetcher((url, tag) -> response).fetch(ENDPOINT, null));
			long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			assertTrue("Returned before absolute deadline", elapsed >= LoginRoutingFetcher.DEADLINE_MS - 100);
			assertTrue("Blocked I/O extended deadline", elapsed < LoginRoutingFetcher.DEADLINE_MS + 3000);
		} finally { release.countDown(); }
	}

}
