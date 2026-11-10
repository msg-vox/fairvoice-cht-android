package org.medicmobile.webapp.mobile;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class LoginRoutingRepositoryTest {
	final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
	final ExecutorService network = Executors.newSingleThreadExecutor();
	final java.util.concurrent.ThreadPoolExecutor background = LoginRoutingRepository.workerExecutor();
	final java.util.concurrent.ScheduledThreadPoolExecutor idleTimer = LoginRoutingRepository.deadlineExecutor();
	final ExecutorService ui = Executors.newSingleThreadExecutor();
	final QueueExecutor worker = new QueueExecutor();
	final QueueExecutor main = new QueueExecutor();
	final MemoryStorage storage = new MemoryStorage();
	final AtomicInteger calls = new AtomicInteger();

	static class QueueExecutor implements Executor {
		final Queue<Runnable> queue = new ArrayDeque<>();
		@Override public void execute(Runnable runnable) { queue.add(runnable); }
		void run() { queue.remove().run(); }
	}

	static class MemoryStorage implements LoginRoutingRepository.Storage {
		LoginRoutingFetcher.Document value;
		boolean failRead;
		boolean failWrite;
		@Override public LoginRoutingFetcher.Document read() throws IOException {
			if (failRead) { throw new IOException("corrupt"); }
			return value;
		}
		@Override public void write(LoginRoutingFetcher.Document document) throws IOException {
			if (failWrite) { throw new IOException("disk full"); }
			value = document;
		}
	}

	LoginRoutingRepository repository(LoginRoutingFetcher.Transport transport) {
		return new LoginRoutingRepository(storage,
			new LoginRoutingFetcher(transport, timer, () -> 0, network), worker, main);
	}

	LoginRoutingRepository repository() {
		return repository((url, tag) -> {
			calls.incrementAndGet();
			return new LoginRoutingFetcherTest.Response(LoginRoutingFetcherTest.fixture());
		});
	}

	@After public void shutdown() {
		timer.shutdownNow(); network.shutdownNow(); background.shutdownNow(); ui.shutdownNow(); idleTimer.shutdownNow();
	}

	@Test public void localLookupDistinguishesMissingValidAndErrorWithoutNetwork() throws Exception {
		LoginRoutingRepository repository = repository();
		assertEquals(LoginRoutingRepository.State.MISSING, repository.readLocal(LoginRoutingFetcherTest.ENDPOINT).state);
		storage.value = LoginRoutingFetcherTest.document();
		assertEquals(LoginRoutingRepository.State.VALID, repository.readLocal(LoginRoutingFetcherTest.ENDPOINT).state);
		assertEquals(LoginRoutingRepository.State.MISSING, repository.readLocal("https://other.example/table").state);
		storage.failRead = true;
		assertEquals(LoginRoutingRepository.State.ERROR, repository.readLocal(LoginRoutingFetcherTest.ENDPOINT).state);
		assertEquals(0, calls.get());
	}

	@Test public void concurrentCallersShareOneDurableRefreshAndMainDelivery() {
		LoginRoutingRepository repository = repository();
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription first = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		LoginRoutingRepository.Subscription second = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		assertEquals(1, worker.queue.size());
		worker.run();
		assertEquals(1, calls.get());
		assertNotNull(storage.value);
		assertTrue(results.isEmpty());
		main.run();
		assertEquals(2, results.size());
		assertSame(storage.value, results.get(0).document);
		first.cancel(); second.cancel();
	}

	@Test public void failedPersistenceOrFetchNeverPublishesOrDamagesPreviousData() throws Exception {
		storage.value = LoginRoutingFetcherTest.document();
		LoginRoutingFetcher.Document previous = storage.value;
		for (boolean diskFailure : new boolean[]{true, false}) {
			storage.failWrite = diskFailure;
			LoginRoutingRepository repository = diskFailure ? repository() : repository((url, tag) -> {
				throw new IOException("network unavailable");
			});
			List<LoginRoutingRepository.Result> results = new ArrayList<>();
			LoginRoutingRepository.Subscription subscription = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
			worker.run(); main.run();
			assertEquals(LoginRoutingRepository.State.ERROR, results.get(0).state);
			assertSame(previous, storage.value);
			subscription.cancel();
		}
	}

	@Test public void corruptCacheCanBeReplacedByFreshValidatedDownload() {
		storage.failRead = true;
		LoginRoutingRepository repository = repository();
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription subscription = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		worker.run(); main.run();
		assertEquals(LoginRoutingRepository.State.VALID, results.get(0).state);
		assertNotNull(storage.value);
		subscription.cancel();
	}

	@Test public void obsoleteEndpointDeliversCancellationAndExplicitCancelSuppressesCallbacks() {
		LoginRoutingRepository repository = repository();
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription old = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		repository.configure("https://other.example/table");
		worker.run();
		assertNull(storage.value);
		main.run();
		assertEquals(LoginRoutingRepository.State.CANCELLED, results.get(0).state);
		LoginRoutingRepository.Subscription current = repository.refresh("https://other.example/table", results::add);
		worker.run();
		current.cancel(); main.run();
		assertEquals(1, results.size());
		assertEquals("https://other.example/table", storage.value.endpoint);
		old.cancel();
	}

	@Test public void queuedCompletionIsRejectedAfterEndpointChangesAwayAndBack() {
		LoginRoutingRepository repository = repository();
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription subscription = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		worker.run();
		repository.configure("https://other.example/table");
		repository.configure(LoginRoutingFetcherTest.ENDPOINT);
		main.run();
		assertEquals(1, results.size());
		assertEquals(LoginRoutingRepository.State.CANCELLED, results.get(0).state);
		subscription.cancel();
	}
	@Test public void endpointChangedDuringNetworkRequestRejectsLateDocument() {
		LoginRoutingRepository[] holder = new LoginRoutingRepository[1];
		holder[0] = repository((url, tag) -> {
			holder[0].configure("https://other.example/table");
			return new LoginRoutingFetcherTest.Response(LoginRoutingFetcherTest.fixture());
		});
		LoginRoutingRepository.Subscription subscription = holder[0].refresh(LoginRoutingFetcherTest.ENDPOINT,
			result -> assertEquals(LoginRoutingRepository.State.CANCELLED, result.state));
		worker.run();
		assertNull(storage.value);
		main.run();
		assertTrue(main.queue.isEmpty());
		subscription.cancel();
	}

	@Test public void configuringEndpointDoesNotWaitForDiskPersistence() throws Exception {
		java.util.concurrent.CountDownLatch writing = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		MemoryStorage slowDisk = new MemoryStorage() {
			@Override public void write(LoginRoutingFetcher.Document document) throws IOException {
				writing.countDown();
				try { release.await(); }
				catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new IOException(exception); }
				super.write(document);
			}
		};
		LoginRoutingRepository repository = new LoginRoutingRepository(slowDisk,
			new LoginRoutingFetcher((url, tag) -> new LoginRoutingFetcherTest.Response(LoginRoutingFetcherTest.fixture()),
				timer, () -> 0, network), background, main);
		LoginRoutingRepository.Subscription subscription = repository.refresh(LoginRoutingFetcherTest.ENDPOINT,
			result -> assertEquals(LoginRoutingRepository.State.CANCELLED, result.state));
		try {
			assertTrue(writing.await(2, java.util.concurrent.TimeUnit.SECONDS));
			ui.submit(() -> repository.configure("https://other.example/table"))
				.get(2, java.util.concurrent.TimeUnit.SECONDS);
		} finally {
			release.countDown();
			background.shutdown(); ui.shutdownNow();
			assertTrue(background.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS));
		}
		main.run();
		assertTrue(main.queue.isEmpty());
		assertEquals(LoginRoutingRepository.State.MISSING, repository.readLocal("https://other.example/table").state);
		subscription.cancel();
	}

	@Test public void escapingStorageErrorCompletesRequestAndAllowsRetry() {
		AssertionError fatal = new AssertionError("storage failure");
		MemoryStorage failing = new MemoryStorage() {
			boolean first = true;
			@Override public void write(LoginRoutingFetcher.Document document) throws IOException {
				if (first) { first = false; throw fatal; }
				super.write(document);
			}
		};
		LoginRoutingRepository repository = new LoginRoutingRepository(failing,
			new LoginRoutingFetcher((url, tag) -> new LoginRoutingFetcherTest.Response(LoginRoutingFetcherTest.fixture()),
				timer, () -> 0, network), worker, main);
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription first = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		assertSame(fatal, assertThrows(AssertionError.class, worker::run));
		main.run();
		assertEquals("execution", results.get(0).failure);
		LoginRoutingRepository.Subscription retry = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		worker.run(); main.run();
		assertEquals(LoginRoutingRepository.State.VALID, results.get(1).state);
		first.cancel(); retry.cancel();
	}

	@Test public void escapingNetworkErrorCompletesRequestAndPropagates() {
		AssertionError fatal = new AssertionError("network failure");
		LoginRoutingRepository repository = repository((url, tag) -> { throw fatal; });
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription subscription = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		assertSame(fatal, assertThrows(AssertionError.class, worker::run));
		main.run();
		assertEquals("execution", results.get(0).failure);
		subscription.cancel();
	}

	@Test public void callbackRunsWithoutLocksAndEndpointChangeCancelsRemainingSubscribers() {
		LoginRoutingRepository repository = repository();
		LoginRoutingRepository.Subscription[] first = new LoginRoutingRepository.Subscription[1];
		first[0] = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, result -> {
			assertFalse(Thread.holdsLock(repository));
			assertFalse(Thread.holdsLock(first[0]));
			try {
				ui.submit(() -> { first[0].cancel(); repository.configure("https://other.example/table"); })
					.get(2, java.util.concurrent.TimeUnit.SECONDS);
			} catch (Exception exception) { throw new AssertionError(exception); }
		});
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription second = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		worker.run(); main.run();
		assertEquals(LoginRoutingRepository.State.CANCELLED, results.get(0).state);
		second.cancel();
	}

	@Test public void failingListenerDoesNotPreventOtherSubscribersOrRetry() {
		LoginRoutingRepository repository = repository();
		LoginRoutingRepository.Subscription first = repository.refresh(LoginRoutingFetcherTest.ENDPOINT,
			result -> { throw new IllegalStateException("listener failure"); });
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription second = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		worker.run(); main.run();
		assertEquals(LoginRoutingRepository.State.VALID, results.get(0).state);
		LoginRoutingRepository.Subscription retry = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		worker.run(); main.run();
		assertEquals(2, results.size());
		first.cancel(); second.cancel(); retry.cancel();
	}

	@Test public void rejectedMainDeliveryDoesNotLeaveActiveRequestWedged() {
		QueueExecutor rejecting = new QueueExecutor() {
			boolean first = true;
			@Override public void execute(Runnable runnable) {
				if (first) { first = false; throw new java.util.concurrent.RejectedExecutionException(); }
				super.execute(runnable);
			}
		};
		LoginRoutingRepository repository = new LoginRoutingRepository(storage,
			new LoginRoutingFetcher((url, tag) -> new LoginRoutingFetcherTest.Response(LoginRoutingFetcherTest.fixture()),
				timer, () -> 0, network), worker, rejecting);
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription first = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		assertThrows(java.util.concurrent.RejectedExecutionException.class, worker::run);
		LoginRoutingRepository.Subscription retry = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		worker.run(); rejecting.run();
		assertEquals(LoginRoutingRepository.State.VALID, results.get(0).state);
		first.cancel(); retry.cancel();
	}

	@Test public void idleWorkersExpireAndScheduledDeadlinesStillRun() throws Exception {
		java.util.concurrent.CountDownLatch retired = new java.util.concurrent.CountDownLatch(2);
		java.util.concurrent.ThreadFactory threads = runnable -> new Thread(() -> {
			try { runnable.run(); }
			finally { retired.countDown(); }
		});
		background.setThreadFactory(threads);
		idleTimer.setThreadFactory(threads);
		background.setKeepAliveTime(5, java.util.concurrent.TimeUnit.MILLISECONDS);
		idleTimer.setKeepAliveTime(5, java.util.concurrent.TimeUnit.MILLISECONDS);
		assertEquals(0, background.getPoolSize());
		assertEquals(0, idleTimer.getPoolSize());
		background.submit(() -> { }).get(2, java.util.concurrent.TimeUnit.SECONDS);
		idleTimer.schedule(() -> { }, 20, java.util.concurrent.TimeUnit.MILLISECONDS)
			.get(2, java.util.concurrent.TimeUnit.SECONDS);
		assertTrue(retired.await(2, java.util.concurrent.TimeUnit.SECONDS));
		assertEquals(0, background.getPoolSize());
		assertEquals(0, idleTimer.getPoolSize());
	}

	@Test public void changingEndpointThroughRefreshCancelsOldCallerAndRunsNewRequest() {
		LoginRoutingRepository repository = repository();
		List<LoginRoutingRepository.Result> oldResults = new ArrayList<>();
		List<LoginRoutingRepository.Result> newResults = new ArrayList<>();
		LoginRoutingRepository.Subscription old = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, oldResults::add);
		LoginRoutingRepository.Subscription current = repository.refresh("https://other.example/table", newResults::add);
		main.run();
		assertEquals(LoginRoutingRepository.State.CANCELLED, oldResults.get(0).state);
		worker.run(); worker.run(); main.run();
		assertEquals(1, calls.get());
		assertEquals("https://other.example/table", newResults.get(0).document.endpoint);
		assertEquals(1, oldResults.size());
		old.cancel(); current.cancel();
	}

}
