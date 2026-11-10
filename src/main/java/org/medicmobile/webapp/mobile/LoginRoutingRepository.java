package org.medicmobile.webapp.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import static org.medicmobile.webapp.mobile.MedicLog.warn;

/** Latest routing only. Session and active-attempt snapshots are owned by their callers. */
final class LoginRoutingRepository {
	/** Implementations serialize reads and atomic writes. */
	interface Storage {
		LoginRoutingFetcher.Document read() throws IOException;
		void write(LoginRoutingFetcher.Document document) throws IOException;
	}

	enum State { VALID, MISSING, ERROR }

	static final class Result {
		final State state;
		final LoginRoutingFetcher.Document document;
		final String failure;

		private Result(State state, LoginRoutingFetcher.Document document, String failure) {
			this.state = state;
			this.document = document;
			this.failure = failure;
		}

		static Result valid(LoginRoutingFetcher.Document document) { return new Result(State.VALID, document, null); }
		static Result missing() { return new Result(State.MISSING, null, null); }
		static Result error(String category) { return new Result(State.ERROR, null, category); }
	}

	interface Listener { void onResult(Result result); }

	/** Caller retains this handle while interested; the repository never retains the listener/activity. */
	static final class Subscription {
		private Listener listener;
		Subscription(Listener listener) { this.listener = listener; }
		synchronized void cancel() { listener = null; }
		synchronized void deliver(Result result) { if (listener != null) { listener.onResult(result); } }
	}

	private static LoginRoutingRepository instance;
	private final Storage storage;
	private final LoginRoutingFetcher fetcher;
	private final Executor worker;
	private final Executor main;
	private String endpoint;
	private final AtomicLong generation = new AtomicLong();
	private final Object persistenceLock = new Object();
	private Request active;

	private static final class Request {
		final String endpoint;
		final long generation;
		final List<WeakReference<Subscription>> listeners = new ArrayList<>();
		Request(String endpoint, long generation) { this.endpoint = endpoint; this.generation = generation; }
	}

	static synchronized LoginRoutingRepository in(Context context) {
		if (instance == null) {
			Handler handler = new Handler(Looper.getMainLooper());
			instance = new LoginRoutingRepository(new LoginRoutingCache(new File(context.getApplicationContext()
				.getFilesDir(), "login-routing.json")), new LoginRoutingFetcher(LoginRoutingFetcher::openHttps,
				Executors.newSingleThreadScheduledExecutor(), SystemClock::elapsedRealtime, Executors.newFixedThreadPool(2)),
				Executors.newSingleThreadExecutor(), handler::post);
		}
		return instance;
	}

	LoginRoutingRepository(Storage storage, LoginRoutingFetcher fetcher, Executor worker, Executor main) {
		this.storage = storage;
		this.fetcher = fetcher;
		this.worker = worker;
		this.main = main;
	}

	/** Invalidates in-flight work and queued deliveries, including when disabling configuration. */
	synchronized void configure(String value) {
		if (value == null ? endpoint == null : value.equals(endpoint)) { return; }
		endpoint = value;
		generation.incrementAndGet();
		active = null;
	}

	/** Local-only lookup; configured-but-unavailable data is never treated as disabled routing. */
	Result readLocal(String value) {
		try {
			LoginRoutingFetcher.checkEndpoint(value);
			LoginRoutingFetcher.Document document = storage.read();
			return document != null && value.equals(document.endpoint) ? Result.valid(document) : Result.missing();
		} catch (IOException | IllegalArgumentException exception) { return Result.error("cache"); }
	}

	synchronized Subscription refresh(String value, Listener listener) {
		configure(value);
		Subscription subscription = new Subscription(listener);
		if (active != null) {
			active.listeners.add(new WeakReference<>(subscription));
			return subscription;
		}
		Request request = new Request(value, generation.get());
		request.listeners.add(new WeakReference<>(subscription));
		active = request;
		try { worker.execute(() -> refresh(request)); }
		catch (RuntimeException exception) { complete(request, Result.error("execution")); }
		return subscription;
	}

	private void refresh(Request request) {
		Result result;
		try {
			Result local = readLocal(request.endpoint);
			LoginRoutingFetcher.Document document = fetcher.fetch(request.endpoint, local.document);
			synchronized (persistenceLock) {
				if (request.generation != generation.get()) { return; }
				try { storage.write(document); }
				catch (IOException exception) {
					complete(request, Result.error("storage"));
					return;
				}
			}
			result = Result.valid(document);
		} catch (IOException exception) {
			result = Result.error("transport");
		} catch (IllegalArgumentException exception) {
			result = Result.error("validation");
		} catch (RuntimeException exception) {
			result = Result.error("execution");
		}
		complete(request, result);
	}

	private synchronized void complete(Request request, Result result) {
		if (request.generation != generation.get()) { return; }
		if (result.state == State.ERROR) { warn(this, "Routing refresh failed: %s", result.failure); }
		main.execute(() -> {
			synchronized (LoginRoutingRepository.this) {
				if (request.generation != generation.get() || !request.equals(active)) { return; }
				active = null;
				for (WeakReference<Subscription> reference : new ArrayList<>(request.listeners)) {
					if (request.generation != generation.get()) { return; }
					Subscription subscription = reference.get();
					if (subscription != null) { subscription.deliver(result); }
				}
			}
		});
	}
}
