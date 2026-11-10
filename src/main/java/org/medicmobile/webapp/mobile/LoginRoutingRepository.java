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
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import static org.medicmobile.webapp.mobile.MedicLog.warn;

/** Latest routing only. Session and active-attempt snapshots are owned by their callers. */
final class LoginRoutingRepository {
	/** Implementations serialize reads and atomic writes. */
	interface Storage {
		LoginRoutingFetcher.Document read() throws IOException;
		void write(LoginRoutingFetcher.Document document) throws IOException;
	}

	enum State { VALID, MISSING, ERROR, CANCELLED }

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
		static Result cancelled() { return new Result(State.CANCELLED, null, "obsolete"); }
	}

	interface Listener { void onResult(Result result); }

	/**
	 * Caller retains this handle while interested; the repository never retains the listener/activity.
	 * Delivery is one-shot. cancel() suppresses callbacks not yet claimed, but cannot stop a callback
	 * already starting on the main executor. Callbacks run without repository or subscription locks.
	 */
	static final class Subscription {
		private Listener listener;
		Subscription(Listener listener) { this.listener = listener; }
		synchronized void cancel() { listener = null; }
		void deliver(Result result) {
			Listener callback;
			synchronized (this) { callback = listener; listener = null; }
			if (callback != null) { callback.onResult(result); }
		}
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
		boolean delivered;
		boolean deliveryQueued;
		Request(String endpoint, long generation) { this.endpoint = endpoint; this.generation = generation; }
	}

	static synchronized LoginRoutingRepository in(Context context) {
		if (instance == null) {
			Handler handler = new Handler(Looper.getMainLooper());
			instance = new LoginRoutingRepository(new LoginRoutingCache(new File(context.getApplicationContext()
				.getFilesDir(), "login-routing.json")), new LoginRoutingFetcher(LoginRoutingFetcher::openHttps,
				deadlineExecutor(), SystemClock::elapsedRealtime, networkExecutor()),
				workerExecutor(), handler::post);
		}
		return instance;
	}

	LoginRoutingRepository(Storage storage, LoginRoutingFetcher fetcher, Executor worker, Executor main) {
		this.storage = storage;
		this.fetcher = fetcher;
		this.worker = worker;
		this.main = main;
	}

	/** Idle process-wide workers expire; saturated networking rejects instead of queuing doomed calls. */
	static ThreadPoolExecutor networkExecutor() {
		return new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
	}

	static ThreadPoolExecutor workerExecutor() {
		ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
		executor.allowCoreThreadTimeOut(true);
		return executor;
	}

	static ScheduledThreadPoolExecutor deadlineExecutor() {
		ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
		executor.setKeepAliveTime(30, TimeUnit.SECONDS);
		executor.allowCoreThreadTimeOut(true);
		executor.setRemoveOnCancelPolicy(true);
		return executor;
	}

	/** Endpoint changes deliver CANCELLED on the main executor, including queued obsolete results. */
	void configure(String value) {
		Request obsolete;
		synchronized (this) { obsolete = configureLocked(value); }
		if (obsolete != null) { complete(obsolete, Result.cancelled()); }
	}

	private Request configureLocked(String value) {
		if (Objects.equals(value, endpoint)) { return null; }
		endpoint = value;
		generation.incrementAndGet();
		Request obsolete = active;
		active = null;
		return obsolete;
	}

	/** Local-only lookup; configured-but-unavailable data is never treated as disabled routing. */
	Result readLocal(String value) {
		try {
			LoginRoutingFetcher.checkEndpoint(value);
			LoginRoutingFetcher.Document document = storage.read();
			return document != null && value.equals(document.endpoint) ? Result.valid(document) : Result.missing();
		} catch (IOException | IllegalArgumentException exception) { return Result.error("cache"); }
	}

	Subscription refresh(String value, Listener listener) {
		Subscription subscription = new Subscription(listener);
		Request obsolete;
		Request request;
		boolean start;
		synchronized (this) {
			obsolete = configureLocked(value);
			start = active == null || active.generation != generation.get()
				|| !Objects.equals(value, active.endpoint);
			if (start) { active = new Request(value, generation.get()); }
			request = active;
			request.listeners.add(new WeakReference<>(subscription));
		}
		if (obsolete != null) { complete(obsolete, Result.cancelled()); }
		if (start) {
			try { worker.execute(() -> refresh(request)); }
			catch (RuntimeException exception) { complete(request, Result.error("execution")); }
			catch (Error failure) { complete(request, Result.error("execution")); throw failure; }
		}
		return subscription;
	}

	private void refresh(Request request) {
		Result result = Result.error("execution");
		try {
			if (request.generation != generation.get()) { return; }
			Result local = readLocal(request.endpoint);
			LoginRoutingFetcher.Document document = fetcher.fetch(request.endpoint, local.document);
			synchronized (persistenceLock) {
				if (request.generation != generation.get()) { return; }
				try { storage.write(document); }
				catch (IOException exception) { result = Result.error("storage"); return; }
			}
			result = Result.valid(document);
		} catch (IOException exception) {
			result = Result.error("transport");
		} catch (IllegalArgumentException exception) {
			result = Result.error("validation");
		} catch (RuntimeException exception) {
			result = Result.error("execution");
		} finally {
			// Clean up even if an Error escapes. Fatal failures still propagate to the executor.
			complete(request, result);
		}
	}

	private void complete(Request request, Result result) {
		synchronized (this) {
			if (request.delivered || request.deliveryQueued) { return; }
			request.deliveryQueued = true;
		}
		try { main.execute(() -> deliver(request, result)); }
		catch (RuntimeException | Error failure) {
			synchronized (this) {
				if (request.equals(active)) { active = null; }
				request.deliveryQueued = false;
			}
			throw failure;
		}
	}

	private void deliver(Request request, Result result) {
		List<WeakReference<Subscription>> listeners;
		synchronized (this) {
			if (request.delivered) { return; }
			request.delivered = true;
			if (request.equals(active)) { active = null; }
			listeners = new ArrayList<>(request.listeners);
			request.listeners.clear();
		}
		if (request.generation == generation.get() && result.state == State.ERROR) {
			warn(this, "Routing refresh failed: %s", result.failure);
		}
		for (WeakReference<Subscription> reference : listeners) {
			Subscription subscription = reference.get();
			if (subscription != null) {
				try { subscription.deliver(request.generation == generation.get() ? result : Result.cancelled()); }
				catch (RuntimeException exception) { warn(this, "Routing result listener failed"); }
			}
		}
	}
}
