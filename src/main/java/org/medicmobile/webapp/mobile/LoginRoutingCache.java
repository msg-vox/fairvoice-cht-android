package org.medicmobile.webapp.mobile;

import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** One app-private atomic record: endpoint, validator, and complete validated document. */
final class LoginRoutingCache implements LoginRoutingRepository.Storage {
	private static final int MAX_RECORD_BYTES = LoginRoutingFetcher.MAX_BYTES * 6 + 16384;
	private final File file;

	LoginRoutingCache(File path) { file = path; }

	@Override public synchronized LoginRoutingFetcher.Document read() throws IOException {
		try (InputStream input = new java.io.FileInputStream(file)) {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			byte[] buffer = new byte[4096];
			int count;
			while ((count = input.read(buffer)) != -1) {
				if (count > MAX_RECORD_BYTES - bytes.size()) { throw new IOException("Cache size"); }
				bytes.write(buffer, 0, count);
			}
			JSONObject record = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
			Object endpoint = record.get("endpoint");
			Object document = record.get("document");
			Object etag = record.get("etag");
			if (!(endpoint instanceof String) || !(document instanceof String)
				|| !(etag == JSONObject.NULL || etag instanceof String)) { throw new IOException("Cache fields"); }
			return new LoginRoutingFetcher.Document((String) endpoint, (String) document,
				etag == JSONObject.NULL ? null : (String) etag);
		} catch (FileNotFoundException exception) {
			if (file.exists()) { throw exception; }
			return null;
		} catch (JSONException | IllegalArgumentException exception) {
			throw new IOException("Invalid routing cache", exception);
		}
	}

	@Override public synchronized void write(LoginRoutingFetcher.Document document) throws IOException {
		byte[] record;
		try {
			record = new JSONObject().put("endpoint", document.endpoint).put("document", document.json)
				.put("etag", document.etag == null ? JSONObject.NULL : document.etag)
				.toString().getBytes(StandardCharsets.UTF_8);
		} catch (JSONException exception) { throw new IOException("Cache serialization", exception); }
		if (record.length > MAX_RECORD_BYTES) { throw new IOException("Cache size"); }
		// On Android, a same-directory rename atomically replaces the old record. A crash
		// before rename leaves only an ignored temporary file beside the previous record.
		File temporary = new File(file.getPath() + ".tmp");
		try (FileOutputStream output = new FileOutputStream(temporary)) {
			output.write(record);
			output.getFD().sync();
		} catch (IOException | RuntimeException exception) {
			if (!temporary.delete() && temporary.exists()) {
				throw new IOException("Cannot remove incomplete cache", exception);
			}
			throw exception;
		}
		if (!temporary.renameTo(file)) { throw new IOException("Cannot replace routing cache"); }
	}
}
