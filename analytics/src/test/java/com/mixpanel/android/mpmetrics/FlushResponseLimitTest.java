package com.mixpanel.android.mpmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.core.app.ApplicationProvider;
import com.mixpanel.android.util.HttpService;
import com.mixpanel.android.util.RemoteService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * A 2xx flush whose response is over the acknowledgement limit is discarded, not retried, so the
 * batch is sent once and then deleted, the same as any other 2xx.
 */
@RunWith(RobolectricTestRunner.class)
public class FlushResponseLimitTest {
  private static final String TOKEN = "Test Flush Response Limit";
  private static final long WAIT_SECONDS = 10;

  private ServerSocket mServer;
  private final AtomicInteger mRequestCount = new AtomicInteger();
  private final AtomicInteger mCleanupCount = new AtomicInteger();
  private volatile CountDownLatch mProbeStored = new CountDownLatch(1);
  private MPDbAdapter mAdapter;
  private MixpanelAPI mMixpanel;

  @Before
  public void setUp() throws IOException {
    final Context context = ApplicationProvider.getApplicationContext();
    mServer = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
    startServerWithOversizedResponses();

    final MPConfig config =
        new MPConfig(new android.os.Bundle(), context, null) {
          @Override
          public String getEventsEndpoint() {
            return "http://127.0.0.1:" + mServer.getLocalPort() + "/track";
          }
        };

    mAdapter =
        new MPDbAdapter(context, "FlushResponseLimit-" + UUID.randomUUID(), config) {
          @Override
          public void cleanupEvents(String last_id, Table table, String token) {
            mCleanupCount.incrementAndGet();
            super.cleanupEvents(last_id, table, token);
          }

          @Override
          public int addJSON(JSONObject message, String token, Table table) {
            final int result = super.addJSON(message, token, table);
            if ("probe".equals(message.optString("event"))) {
              mProbeStored.countDown();
            }
            return result;
          }
        };

    final AnalyticsMessages messages =
        new AnalyticsMessages(context, config) {
          @Override
          protected MPDbAdapter makeDbAdapter(Context unused) {
            return mAdapter;
          }

          @Override
          protected RemoteService getPoster() {
            return new HttpService();
          }
        };

    final Future<SharedPreferences> preferences = new TestUtils.EmptyPreferences(context);
    mMixpanel =
        new TestUtils.CleanMixpanelAPI(context, preferences, TOKEN) {
          @Override
          protected AnalyticsMessages getAnalyticsMessages() {
            return messages;
          }
        };
  }

  @After
  public void tearDown() throws IOException {
    mServer.close();
    try {
      mMixpanel.getAnalyticsMessages().hardKill();
    } catch (RuntimeException ignored) {
      // best effort, the worker may already be gone
    }
    mAdapter.deleteDB();
  }

  @Test
  public void oversizedResponseSendsTheBatchOnceAndDeletesIt() throws Exception {
    mMixpanel.track("oversized-response", null);
    mMixpanel.flush();

    waitForRequests(1);
    // The worker handles messages in order, so once the probe is stored the flush has finished
    mMixpanel.track("probe", null);
    assertTrue(mProbeStored.await(WAIT_SECONDS, TimeUnit.SECONDS));

    assertEquals("the batch must be sent exactly once", 1, mRequestCount.get());
    assertEquals("the batch must be deleted", 1, mCleanupCount.get());
    final String[] queued = mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN);
    assertTrue(queued == null || !containsEvent(new JSONArray(queued[1]), "oversized-response"));
  }

  private static boolean containsEvent(JSONArray events, String name) throws JSONException {
    for (int i = 0; i < events.length(); i++) {
      if (name.equals(events.getJSONObject(i).optString("event"))) {
        return true;
      }
    }
    return false;
  }

  private void waitForRequests(int expected) throws InterruptedException {
    final long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_SECONDS);
    while (mRequestCount.get() < expected && System.currentTimeMillis() < deadline) {
      Thread.sleep(25);
    }
    assertTrue("flush request was not sent", mRequestCount.get() >= expected);
  }

  // Answers every request with a 200 whose body is far over the acknowledgement limit
  private void startServerWithOversizedResponses() {
    final Thread serverThread =
        new Thread(
            () -> {
              while (!mServer.isClosed()) {
                try (Socket socket = mServer.accept()) {
                  mRequestCount.incrementAndGet();
                  readThroughRequestHeaders(socket.getInputStream());
                  final OutputStream out = socket.getOutputStream();
                  out.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                  final byte[] chunk = new byte[8192];
                  for (int sent = 0; sent < 2 * 1024 * 1024; sent += chunk.length) {
                    out.write(chunk);
                  }
                  out.flush();
                } catch (IOException clientHungUpOrServerClosed) {
                  // the client closes the connection once it has read up to the limit
                }
              }
            });
    serverThread.setDaemon(true);
    serverThread.start();
  }

  private static void readThroughRequestHeaders(InputStream in) throws IOException {
    int matched = 0;
    final byte[] terminator = {'\r', '\n', '\r', '\n'};
    while (matched < terminator.length) {
      final int next = in.read();
      if (next < 0) {
        return;
      }
      matched = next == terminator[matched] ? matched + 1 : (next == terminator[0] ? 1 : 0);
    }
    while (in.available() > 0) {
      in.read(new byte[in.available()]);
    }
  }
}
