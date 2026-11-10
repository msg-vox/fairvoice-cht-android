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
	final ExecutorService background = Executors.newSingleThreadExecutor();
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
		timer.shutdownNow(); network.shutdownNow(); background.shutdownNow(); ui.shutdownNow();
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

	@Test public void obsoleteEndpointCannotPersistOrDeliverAndCancellationSuppressesCallbacks() {
		LoginRoutingRepository repository = repository();
		List<LoginRoutingRepository.Result> results = new ArrayList<>();
		LoginRoutingRepository.Subscription old = repository.refresh(LoginRoutingFetcherTest.ENDPOINT, results::add);
		repository.configure("https://other.example/table");
		worker.run();
		assertNull(storage.value);
		assertTrue(main.queue.isEmpty());
		LoginRoutingRepository.Subscription current = repository.refresh("https://other.example/table", results::add);
		worker.run();
		current.cancel(); main.run();
		assertTrue(results.isEmpty());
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
		assertTrue(results.isEmpty());
		subscription.cancel();
	}
	@Test public void endpointChangedDuringNetworkRequestRejectsLateDocument() {
		LoginRoutingRepository[] holder = new LoginRoutingRepository[1];
		holder[0] = repository((url, tag) -> {
			holder[0].configure("https://other.example/table");
			return new LoginRoutingFetcherTest.Response(LoginRoutingFetcherTest.fixture());
		});
		LoginRoutingRepository.Subscription subscription = holder[0].refresh(LoginRoutingFetcherTest.ENDPOINT,
			result -> fail("Obsolete result delivered"));
		worker.run();
		assertNull(storage.value);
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
			result -> fail("Obsolete completion delivered"));
		try {
			assertTrue(writing.await(2, java.util.concurrent.TimeUnit.SECONDS));
			ui.submit(() -> repository.configure("https://other.example/table"))
				.get(2, java.util.concurrent.TimeUnit.SECONDS);
		} finally {
			release.countDown();
			background.shutdown(); ui.shutdownNow();
			assertTrue(background.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS));
			subscription.cancel();
		}
		assertTrue(main.queue.isEmpty());
		assertEquals(LoginRoutingRepository.State.MISSING, repository.readLocal("https://other.example/table").state);
	}

}
