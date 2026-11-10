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
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

/** Dedicated, bounded transport. Never uses WebView networking or its cookie store. */
final class LoginRoutingFetcher {
	static final int MAX_BYTES = 256 * 1024;
	static final int DEADLINE_MS = 15000;

	interface Transport {
		Response open(String endpoint, String etag) throws IOException;
	}

	interface Response extends AutoCloseable {
		int status() throws IOException;
		String contentType();
		String etag();
		InputStream body() throws IOException;
		void close();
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

	LoginRoutingFetcher(Transport transport, ScheduledExecutorService deadlines, Clock clock, ExecutorService network) {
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
		};
	}

	Document fetch(String endpoint, Document cached) throws IOException {
		checkEndpoint(endpoint);
		Future<Document> future = network.submit(() -> fetchBlocking(endpoint, cached));
		try { return future.get(DEADLINE_MS, TimeUnit.MILLISECONDS); }
		catch (TimeoutException exception) { throw new IOException("Deadline", exception); }
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted", exception);
		} catch (ExecutionException exception) {
			Throwable cause = exception.getCause();
			if (cause instanceof IOException) { throw (IOException) cause; }
			if (cause instanceof IllegalArgumentException) { throw (IllegalArgumentException) cause; }
			throw new IOException("Transport", cause);
		} finally { future.cancel(true); }
	}

	private Document fetchBlocking(String endpoint, Document cached) throws IOException {
		Document matching = cached != null && endpoint.equals(cached.endpoint) ? cached : null;
		long start = clock.millis();
		try (Response response = transport.open(endpoint, matching == null ? null : matching.etag)) {
			ScheduledFuture<?> timeout = deadlines.schedule(response::close, DEADLINE_MS, TimeUnit.MILLISECONDS);
			try {
				checkDeadline(start);
				int status = response.status();
				checkDeadline(start);
				if (status == 304 && matching != null) { return matching; }
				if (status != 200) { throw new IOException("HTTP status"); }
				String type = response.contentType();
				if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
					throw new IOException("Content type");
				}
				String json;
				try (InputStream body = response.body()) { json = readBounded(body, start); }
				Document document = new Document(endpoint, json, response.etag());
				checkDeadline(start);
				return document;
			} finally { timeout.cancel(false); }
		}
	}

	private String readBounded(InputStream body, long start) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		byte[] buffer = new byte[4096];
		int count;
		while ((count = body.read(buffer)) != -1) {
			checkDeadline(start);
			if (count > MAX_BYTES - bytes.size()) { throw new IOException("Response size"); }
			bytes.write(buffer, 0, count);
		}
		checkDeadline(start);
		return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
			.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
	}

	private void checkDeadline(long start) throws IOException {
		if (Thread.currentThread().isInterrupted() || clock.millis() - start >= DEADLINE_MS) { throw new IOException("Deadline"); }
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

	private static String checkedEtag(String value) {
		if (value != null && (value.contains("\r") || value.contains("\n"))) {
			throw new IllegalArgumentException("Invalid ETag");
		}
		return value;
	}
}
