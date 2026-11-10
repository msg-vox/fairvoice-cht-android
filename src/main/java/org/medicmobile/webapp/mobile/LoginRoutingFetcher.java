package org.medicmobile.webapp.mobile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

/** Dedicated, bounded transport. Never uses WebView networking or its cookie store. */
final class LoginRoutingFetcher {
	static final int MAX_BYTES = 256 * 1024;
	static final int DEADLINE_MS = 15000;
	static final int MAX_ETAG_CHARS = 4096;

	interface Transport {
		Response open(String endpoint, String etag) throws IOException;
	}

	interface Response extends AutoCloseable {
		int status() throws IOException;
		String contentType();
		String etag();
		InputStream body() throws IOException;
		void close();
		default void setTimeout(int millis) { /* Optional for injected transports. */ }
	}

	interface Clock { long millis(); }

	static final class Document {
		final String endpoint;
		final String json;
		final String etag;
		final LoginRouting routing;

		Document(String endpoint, String json, String etag) {
			checkEndpoint(endpoint);
			if (json == null || json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
				throw new IllegalArgumentException("Routing document size");
			}
			this.routing = LoginRouting.parseJson(json);
			this.endpoint = endpoint;
			this.json = json;
			this.etag = checkedEtag(etag);
		}
	}

	private final Transport transport;
	private final ScheduledExecutorService deadlines;
	private final Clock clock;
	private final ExecutorService network;
	private final int deadlineMillis;

	LoginRoutingFetcher(Transport transport, ScheduledExecutorService deadlines, Clock clock, ExecutorService network) {
		this(transport, deadlines, clock, network, DEADLINE_MS);
	}

	LoginRoutingFetcher(Transport transport, ScheduledExecutorService deadlines, Clock clock,
		ExecutorService network, int deadlineMillis) {
		if (deadlineMillis <= 0) { throw new IllegalArgumentException("Invalid deadline"); }
		this.deadlineMillis = deadlineMillis;
		this.transport = transport;
		this.deadlines = deadlines;
		this.clock = clock;
		this.network = network;
	}

	/** open() must only allocate a response; blocking I/O belongs in status()/body(). */
	static Response openHttps(String endpoint, String etag) throws IOException {
		return prepareHttps((HttpsURLConnection) URI.create(endpoint).toURL().openConnection(), etag);
	}

	static Response prepareHttps(HttpsURLConnection connection, String etag) throws IOException {
		checkedEtag(etag);
		connection.setRequestMethod("GET");
		connection.setInstanceFollowRedirects(false);
		connection.setConnectTimeout(DEADLINE_MS);
		connection.setReadTimeout(DEADLINE_MS);
		connection.setUseCaches(false);
		connection.setAllowUserInteraction(false);
		connection.setRequestProperty("Accept", "application/json");
		connection.setRequestProperty("Accept-Encoding", "identity");
		connection.setRequestProperty("Cookie", "");
		connection.setRequestProperty("Authorization", "");
		if (etag != null) { connection.setRequestProperty("If-None-Match", etag); }
		return new Response() {
			@Override public int status() throws IOException { return connection.getResponseCode(); }
			@Override public String contentType() { return connection.getContentType(); }
			@Override public String etag() { return connection.getHeaderField("ETag"); }
			@Override public InputStream body() throws IOException { return connection.getInputStream(); }
			@Override public void close() { connection.disconnect(); }
			@Override public void setTimeout(int millis) {
				connection.setConnectTimeout(millis);
				connection.setReadTimeout(millis);
			}
		};
	}

	Document fetch(String endpoint, Document cached) throws IOException {
		checkEndpoint(endpoint);
		long start = clock.millis();
		Future<Document> future;
		try { future = network.submit(() -> fetchBlocking(endpoint, cached, start)); }
		catch (RejectedExecutionException exception) { throw new IOException("Network busy", exception); }
		try { return future.get(remaining(start), TimeUnit.MILLISECONDS); }
		catch (TimeoutException exception) { throw new IOException("Deadline", exception); }
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted", exception);
		} catch (ExecutionException exception) {
			Throwable cause = exception.getCause();
			if (cause instanceof Error) { throw (Error) cause; }
			if (cause instanceof IOException) { throw (IOException) cause; }
			if (cause instanceof IllegalArgumentException) { throw (IllegalArgumentException) cause; }
			throw new IOException("Transport", cause);
		} finally { future.cancel(true); }
	}

	private Document fetchBlocking(String endpoint, Document cached, long start) throws IOException {
		Document matching = cached != null && endpoint.equals(cached.endpoint) ? cached : null;
		try (Response response = transport.open(endpoint, matching == null ? null : matching.etag)) {
			ScheduledFuture<?> timeout = deadlines.schedule(response::close, remaining(start), TimeUnit.MILLISECONDS);
			try {
				response.setTimeout(remaining(start));
				int status = response.status();
				checkDeadline(start);
				if (status == 304 && matching != null) { return matching; }
				if (status != 200) { throw new IOException("HTTP status"); }
				String type = response.contentType();
				if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
					throw new IOException("Content type");
				}
				String json;
				response.setTimeout(remaining(start));
				try (InputStream body = response.body()) { json = readBounded(body, start, response); }
				Document document = new Document(endpoint, json, response.etag());
				checkDeadline(start);
				return document;
			} finally { timeout.cancel(false); }
		}
	}

	private String readBounded(InputStream body, long start, Response response) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		byte[] buffer = new byte[4096];
		int count;
		while (true) {
			response.setTimeout(remaining(start));
			count = body.read(buffer);
			if (count == -1) { break; }
			checkDeadline(start);
			if (count > MAX_BYTES - bytes.size()) { throw new IOException("Response size"); }
			bytes.write(buffer, 0, count);
		}
		checkDeadline(start);
		return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
			.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
	}

	private void checkDeadline(long start) throws IOException {
		remaining(start);
	}

	static void checkEndpoint(String endpoint) {
		if (endpoint == null || endpoint.isEmpty()) { throw new IllegalArgumentException("Missing routing endpoint"); }
		try {
			URI uri = new URI(endpoint);
			if (!"https".equals(uri.getScheme()) || uri.getHost() == null
				|| uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
				throw new IllegalArgumentException("Invalid routing endpoint");
			}
		} catch (URISyntaxException exception) {
			throw new IllegalArgumentException("Invalid routing endpoint", exception);
		}
	}

	private int remaining(long start) throws IOException {
		long millis = deadlineMillis - (clock.millis() - start);
		if (Thread.currentThread().isInterrupted() || millis <= 0) { throw new IOException("Deadline"); }
		return (int) Math.min(millis, deadlineMillis);
	}

	private static String checkedEtag(String value) {
		if (value == null) { return null; }
		int start = value.startsWith("W/") ? 2 : 0;
		if (value.length() > MAX_ETAG_CHARS || value.length() < start + 2
			|| value.charAt(start) != '"' || value.charAt(value.length() - 1) != '"') {
			throw new IllegalArgumentException("Invalid ETag");
		}
		for (int index = start + 1; index < value.length() - 1; index++) {
			char character = value.charAt(index);
			if (character < 0x21 || character == '"' || character == 0x7f || character > 0xff) {
				throw new IllegalArgumentException("Invalid ETag");
			}
		}
		return value;
	}
}
