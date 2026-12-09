package com.mixpanel.android.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class HttpServiceResponseLimitTest {

  private ServerSocket mServer;
  private Thread mServerThread;
  private final AtomicInteger mRequestCount = new AtomicInteger();

  @Before
  public void setUp() throws IOException {
    mServer = new ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"));
  }

  @After
  public void tearDown() throws IOException {
    mServer.close();
    if (mServerThread != null) {
      mServerThread.interrupt();
    }
  }

  @Test
  public void slurpReturnsBodyWithinLimit() throws IOException {
    final byte[] body = "{\"status\":1,\"error\":null}".getBytes(StandardCharsets.UTF_8);
    assertArrayEquals(body, HttpService.slurp(new ByteArrayInputStream(body), 1024, 5_000));
  }

  @Test
  public void slurpAcceptsBodyExactlyAtLimit() throws IOException {
    final byte[] body = new byte[20_000];
    assertEquals(body.length, HttpService.slurp(new ByteArrayInputStream(body), body.length, 5_000).length);
  }

  @Test
  public void slurpDiscardsEndlessBodyAtTheLimitWithoutBufferingIt() throws IOException {
    final long[] bytesServed = {0};
    final InputStream endless =
        new InputStream() {
          @Override
          public int read() {
            bytesServed[0]++;
            return 0;
          }

          @Override
          public int read(byte[] buffer, int offset, int length) {
            bytesServed[0] += length;
            return length;
          }
        };

    final byte[] body = HttpService.slurp(endless, 64 * 1024, 30_000);
    assertEquals("a body over the limit is discarded", 0, body.length);
    assertTrue("read stopped soon after the limit", bytesServed[0] <= 64 * 1024 + 8192);
  }

  @Test
  public void slurpDiscardsBodyThatTricklesPastTheDeadline() throws IOException {
    final InputStream trickle =
        new InputStream() {
          @Override
          public int read() throws IOException {
            return read(new byte[1], 0, 1);
          }

          @Override
          public int read(byte[] buffer, int offset, int length) throws IOException {
            try {
              Thread.sleep(20);
            } catch (InterruptedException e) {
              throw new IOException(e);
            }
            buffer[offset] = 0;
            return 1;
          }
        };

    final long startMillis = System.currentTimeMillis();
    final byte[] body = HttpService.slurp(trickle, 1024 * 1024, 200);
    assertEquals("a body cut off at the deadline is discarded", 0, body.length);
    assertTrue(System.currentTimeMillis() - startMillis < 5_000);
  }

  @Test
  public void postResponseOverTheAcknowledgementLimitIsDiscardedAndNotResent() throws Exception {
    serveBodies(HttpService.MAX_ACKNOWLEDGEMENT_RESPONSE_BYTES * 100);

    final RemoteService.RequestResult result =
        new HttpService().performRequest(url("/track"), null, dataParams(), null, null, null);

    assertEquals(0, result.getResponse().length);
    assertEquals("the POST must not be retried", 1, mRequestCount.get());
  }

  @Test
  public void postAcknowledgementWithinTheLimitSucceeds() throws Exception {
    serveBodies(1);

    final RemoteService.RequestResult result =
        new HttpService().performRequest(url("/track"), null, dataParams(), null, null, null);

    assertEquals(1, result.getResponse().length);
  }

  @Test
  public void flagsResponseLargerThanAnAcknowledgementIsAccepted() throws Exception {
    final long flagsSize = HttpService.MAX_ACKNOWLEDGEMENT_RESPONSE_BYTES * 4;
    serveBodies(flagsSize);

    final RemoteService.RequestResult result =
        new HttpService()
            .performRequest(
                RemoteService.HttpMethod.GET, url("/flags"), null, null, null, null, null);

    assertEquals(flagsSize, result.getResponse().length);
  }

  @Test
  public void flagsResponseOverTheFlagsLimitIsDiscardedAndNotRefetched() throws Exception {
    serveBodies(HttpService.MAX_FLAGS_RESPONSE_BYTES + 1);

    final RemoteService.RequestResult result =
        new HttpService()
            .performRequest(RemoteService.HttpMethod.GET, url("/flags"), null, null, null, null, null);

    assertEquals(0, result.getResponse().length);
    assertEquals("the fetch must not be retried", 1, mRequestCount.get());
  }

  @Test
  public void oversizedErrorBodyStillReportsTheClientError() throws Exception {
    serveBodies(HttpService.MAX_ACKNOWLEDGEMENT_RESPONSE_BYTES * 100, "400 Bad Request");

    try {
      new HttpService().performRequest(url("/track"), null, dataParams(), null, null, null);
      fail("A 4xx response must fail the request");
    } catch (RemoteService.ClientErrorException expected) {
      assertEquals(400, expected.getResponseCode());
    }
  }

  private String url(String path) {
    return "http://127.0.0.1:" + mServer.getLocalPort() + path;
  }

  private static Map<String, Object> dataParams() {
    final Map<String, Object> params = new HashMap<>();
    params.put("data", "W10=");
    return params;
  }

  private void serveBodies(final long bodyBytes) {
    serveBodies(bodyBytes, "200 OK");
  }

  // Answers every connection with the given status and a body of bodyBytes zero-valued bytes
  private void serveBodies(final long bodyBytes, final String status) {
    mServerThread =
        new Thread(
            () -> {
              while (!mServer.isClosed()) {
                try (Socket socket = mServer.accept()) {
                  mRequestCount.incrementAndGet();
                  drainRequestHead(socket.getInputStream());
                  final OutputStream out = socket.getOutputStream();
                  out.write(
                      ("HTTP/1.1 " + status + "\r\nConnection: close\r\n\r\n")
                          .getBytes(StandardCharsets.US_ASCII));
                  final byte[] chunk = new byte[8192];
                  for (long sent = 0; sent < bodyBytes; sent += chunk.length) {
                    out.write(chunk, 0, (int) Math.min(chunk.length, bodyBytes - sent));
                  }
                  out.flush();
                } catch (IOException clientHungUpOrServerClosed) {
                  // the client closes the connection once it has read up to the limit
                }
              }
            });
    mServerThread.setDaemon(true);
    mServerThread.start();
  }

  // Reads through the blank line that ends the request headers, then whatever body is already sent
  private static void drainRequestHead(InputStream in) throws IOException {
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
