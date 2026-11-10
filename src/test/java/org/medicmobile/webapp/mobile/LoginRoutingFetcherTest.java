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
	final java.util.concurrent.ThreadPoolExecutor boundedNetwork = LoginRoutingRepository.networkExecutor();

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

	@After public void shutdown() { timer.shutdownNow(); network.shutdownNow(); boundedNetwork.shutdownNow(); }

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
			assertThrows(IOException.class, () -> new LoginRoutingFetcher((url, tag) -> response, timer, time::get, network, 100)
				.fetch(ENDPOINT, null));
			long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			assertTrue("Returned before absolute deadline", elapsed >= 75);
			assertTrue("Blocked I/O extended deadline", elapsed < 2000);
		} finally { release.countDown(); }
	}

	@Test public void acceptsHostOnlyEndpointsAndOptionalPathsAndQueries() {
		for (String endpoint : new String[]{"https://routing.example", "https://routing.example/",
			"https://routing.example/table.json?version=1"}) {
			LoginRoutingFetcher.checkEndpoint(endpoint);
		}
	}

	@Test public void validatesEntityTagSyntaxAndSizeBeforeCaching() throws Exception {
		for (String etag : new String[]{"*", "unquoted", "w/\"tag\"", "\"two\"tags\"", "\"space tag\"",
			"\"tab\t\"", "\"nul\u0000\"", "\"del\u007f\"", "\"unicode\u0100\"",
			"\"" + "a".repeat(LoginRoutingFetcher.MAX_ETAG_CHARS) + "\""}) {
			assertThrows(IllegalArgumentException.class, () -> new LoginRoutingFetcher.Document(ENDPOINT, fixture(), etag));
		}
		for (String etag : new String[]{null, "\"\"", "\"tag\"", "W/\"tag\"", "\"opaque\u00ff\""}) {
			assertEquals(etag, new LoginRoutingFetcher.Document(ENDPOINT, fixture(), etag).etag);
		}
	}

	@Test public void lateOpenIsClosedWithoutStartingAnotherIoPhase() throws Exception {
		Response response = new Response(fixture()) {
			@Override public int status() { fail("Deadline elapsed during open"); return 200; }
		};
		assertThrows(IOException.class, () -> fetcher((url, tag) -> {
			time.set(LoginRoutingFetcher.DEADLINE_MS);
			return response;
		}).fetch(ENDPOINT, null));
		// Wait for the cancelled task to finish cleanup before asserting across threads.
		network.submit(() -> { }).get(2, java.util.concurrent.TimeUnit.SECONDS);
		assertTrue(response.closed);
	}

	@Test public void connectionAndBodyTimeoutsUseOnlyRemainingBudget() throws Exception {
		java.util.List<Integer> budgets = new java.util.ArrayList<>();
		Response response = new Response(fixture()) {
			@Override public void setTimeout(int millis) { budgets.add(millis); }
			@Override public int status() { time.addAndGet(50); return 200; }
		};
		assertNotNull(fetcher((url, tag) -> {
			time.set(LoginRoutingFetcher.DEADLINE_MS - 100);
			return response;
		}).fetch(ENDPOINT, null));
		assertEquals(Integer.valueOf(100), budgets.get(0));
		assertEquals(Integer.valueOf(50), budgets.get(1));
	}

	@Test public void fatalNetworkErrorsAreNotConvertedToTransportFailures() {
		AssertionError fatal = new AssertionError("fatal network task");
		assertSame(fatal, assertThrows(AssertionError.class,
			() -> fetcher((url, tag) -> { throw fatal; }).fetch(ENDPOINT, null)));
	}

	@Test public void saturatedNetworkStillCompletesEachRepositoryRequestWithoutQueuing() throws Exception {
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(2);
		java.util.concurrent.CountDownLatch responsesClosed = new java.util.concurrent.CountDownLatch(2);
		java.util.concurrent.CountDownLatch retired = new java.util.concurrent.CountDownLatch(2);
		java.util.concurrent.atomic.AtomicBoolean stalled = new java.util.concurrent.atomic.AtomicBoolean(true);
		boundedNetwork.setKeepAliveTime(5, java.util.concurrent.TimeUnit.MILLISECONDS);
		boundedNetwork.setThreadFactory(runnable -> new Thread(() -> {
			try { runnable.run(); }
			finally { retired.countDown(); }
		}));
		LoginRoutingFetcher fetcher = new LoginRoutingFetcher((url, tag) -> {
			entered.countDown();
			boolean released = !stalled.get();
			while (!released) {
				try { release.await(); released = true; }
				catch (InterruptedException exception) { released = false; }
			}
			return new Response(fixture()) {
				@Override public void close() { super.close(); responsesClosed.countDown(); }
			};
		}, timer, () -> java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()), boundedNetwork, 100);
		LoginRoutingRepositoryTest.QueueExecutor worker = new LoginRoutingRepositoryTest.QueueExecutor();
		LoginRoutingRepositoryTest.QueueExecutor main = new LoginRoutingRepositoryTest.QueueExecutor();
		LoginRoutingRepositoryTest.MemoryStorage storage = new LoginRoutingRepositoryTest.MemoryStorage();
		LoginRoutingRepository repository = new LoginRoutingRepository(storage, fetcher, worker, main);
		java.util.List<LoginRoutingRepository.Result> results = new java.util.ArrayList<>();
		java.util.List<LoginRoutingRepository.Subscription> subscriptions = new java.util.ArrayList<>();
		try {
			for (int attempt = 0; attempt < 4; attempt++) {
				subscriptions.add(repository.refresh(ENDPOINT, results::add));
				worker.run(); main.run();
				assertEquals(attempt + 1, results.size());
				assertEquals("transport", results.get(attempt).failure);
			}
			assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
			assertEquals(2, boundedNetwork.getLargestPoolSize());
			assertTrue(boundedNetwork.getQueue().isEmpty());
			assertNull(storage.value);
		} finally { release.countDown(); }
		assertTrue(responsesClosed.await(2, java.util.concurrent.TimeUnit.SECONDS));
		assertTrue(retired.await(2, java.util.concurrent.TimeUnit.SECONDS));
		assertNull(storage.value);
		stalled.set(false);
		subscriptions.add(repository.refresh(ENDPOINT, results::add));
		worker.run(); main.run();
		assertEquals(LoginRoutingRepository.State.VALID, results.get(4).state);
		assertNotNull(storage.value);
		for (LoginRoutingRepository.Subscription subscription : subscriptions) { subscription.cancel(); }
	}

}
