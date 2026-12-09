package com.mixpanel.android.mpmetrics;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.mixpanel.android.identity.MixpanelIdentity;
import com.mixpanel.android.util.MPLog;
import com.mixpanel.android.util.OfflineMode;
import com.mixpanel.android.util.ProxyServerInteractor;
import com.mixpanel.android.util.RemoteService;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Field;
import java.net.URLEncoder;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
public class FeatureFlagManagerTest {

  private FeatureFlagManager mFeatureFlagManager;
  private MockFeatureFlagDelegate mMockDelegate;
  private MockRemoteService mMockRemoteService;
  private MPConfig mTestConfig;
  private Context mContext;
  private int mPreviousLogLevel;

  private static final String TEST_SERVER_URL = "https://test.mixpanel.com";
  private static final String TEST_DISTINCT_ID = "test_distinct_id";
  private static final String TEST_TOKEN = "test_token";
  private static final long ASYNC_TEST_TIMEOUT_MS = 2000; // 2 seconds

  /**
   * Flushes all background loopers and the main looper repeatedly to drive
   * async Handler-based operations to completion in Robolectric.
   *
   * <p>Sibling test classes (e.g. {@code MixpanelBasicTest}) create real {@code MixpanelAPI}
   * instances without per-test teardown, so {@link ShadowLooper#getAllLoopers()} can include
   * loopers whose queued handlers reference state torn down between tests (closed SQLite
   * cursors, etc.). Idling those throws — swallow it here so unrelated tests don't fail.
   */
  private void flushAllLoopers() {
    for (int i = 0; i < 10; i++) {
      idleAllLoopers();
      try { Thread.sleep(50); } catch (InterruptedException ignored) {}
      idleAllLoopers();
    }
  }

  private void idleAllLoopers() {
    LooperTestUtils.idleAllLoopers();
  }

  /**
   * Waits for flags to become ready by flushing loopers.
   */
  private void waitForFlagsReady() {
    for (int i = 0; i < 30; i++) {
      if (mFeatureFlagManager.areFlagsReady()) {
        // Flush once more to process any pending callbacks
        flushAllLoopers();
        return;
      }
      flushAllLoopers();
    }
  }

  // Helper class for capturing requests made to the mock service
  private static class CapturedRequest {
    final String endpointUrl;
    final Map<String, String> headers;
    final byte[] requestBodyBytes;

    CapturedRequest(String endpointUrl, Map<String, String> headers, byte[] requestBodyBytes) {
      this.endpointUrl = endpointUrl;
      this.headers = headers;
      this.requestBodyBytes = requestBodyBytes;
    }

    public JSONObject getRequestBodyAsJson() throws JSONException {
      if (requestBodyBytes == null) return null;
      return new JSONObject(new String(requestBodyBytes, StandardCharsets.UTF_8));
    }

    public Map<String, String> getQueryParameters() throws JSONException, UnsupportedEncodingException {
      Map<String, String> params = new HashMap<>();
      if (endpointUrl.contains("?")) {
        String query = endpointUrl.substring(endpointUrl.indexOf("?") + 1);
        String[] pairs = query.split("&");
        for (String pair : pairs) {
          String[] keyValue = pair.split("=", 2);
          if (keyValue.length == 2) {
            String key = URLDecoder.decode(keyValue[0], "UTF-8");
            String value = URLDecoder.decode(keyValue[1], "UTF-8");
            params.put(key, value);
          }
        }
      }
      return params;
    }

    public JSONObject getContextFromQueryParams() throws JSONException, UnsupportedEncodingException {
      Map<String, String> params = getQueryParameters();
      String contextString = params.get("context");
      if (contextString != null && !contextString.trim().isEmpty()) {
        return new JSONObject(contextString);
      }
      return null;
    }
  }

  private static class MockFeatureFlagDelegate implements FeatureFlagDelegate {
    MPConfig configToReturn;
    String distinctIdToReturn = TEST_DISTINCT_ID;
    String anonymousIdToReturn = "test_anonymous_id";
    String tokenToReturn = TEST_TOKEN;
    List<TrackCall> trackCalls = new ArrayList<>();
    CountDownLatch trackCalledLatch; // Optional: for tests waiting for track

    static class TrackCall {
      final String eventName;
      final JSONObject properties;

      TrackCall(String eventName, JSONObject properties) {
        this.eventName = eventName;
        this.properties = properties;
      }
    }

    public MockFeatureFlagDelegate(MPConfig config) {
      this.configToReturn = config;
    }

    @Override
    public MPConfig getMPConfig() {
      return configToReturn;
    }

    @Override
    public String getDistinctId() {
      return distinctIdToReturn;
    }

    @Override
    public String getAnonymousId() {
      return anonymousIdToReturn;
    }

    @Override
    public MixpanelIdentity getIdentity() {
      return null;
    }

    @Override
    public void track(String eventName, JSONObject properties) {
      MPLog.v("FeatureFlagManagerTest", "MockDelegate.track called: " + eventName);
      trackCalls.add(new TrackCall(eventName, properties));
      if (trackCalledLatch != null) {
        trackCalledLatch.countDown();
      }
    }

    @Override
    public String getToken() {
      return tokenToReturn;
    }

    public void resetTrackCalls() {
      trackCalls.clear();
      trackCalledLatch = null;
    }
  }

  private static class MockRemoteService implements RemoteService {
    // Queue to hold responses/exceptions to be returned by performRequest
    private final BlockingQueue<Object> mResults = new ArrayBlockingQueue<>(10);
    // Queue to capture actual requests made
    private final BlockingQueue<CapturedRequest> mCapturedRequests = new ArrayBlockingQueue<>(10);

    @Override
    public boolean isOnline(Context context, OfflineMode offlineMode) {
      return true; // Assume online for tests unless specified
    }

    @Override
    public void checkIsServerBlocked() {
      // No-op for tests
    }

    @Override
    public RemoteService.RequestResult performRequest(
        @NonNull String endpointUrl,
        @Nullable ProxyServerInteractor interactor,
        @Nullable Map<String, Object> params,
        @Nullable Map<String, String> headers,
        @Nullable byte[] requestBodyBytes,
        @Nullable SSLSocketFactory socketFactory)
        throws ServiceUnavailableException, IOException {
      // Delegate to new method with POST as default for backward compatibility
      return performRequest(RemoteService.HttpMethod.POST, endpointUrl, interactor, params, headers, requestBodyBytes, socketFactory);
    }

    @Override
    public RemoteService.RequestResult performRequest(
        @NonNull RemoteService.HttpMethod method,
        @NonNull String endpointUrl,
        @Nullable ProxyServerInteractor interactor,
        @Nullable Map<String, Object> params,
        @Nullable Map<String, String> headers,
        @Nullable byte[] requestBodyBytes,
        @Nullable SSLSocketFactory socketFactory)
        throws ServiceUnavailableException, IOException {

      // Build URL with query parameters for GET requests (mimic real HttpService behavior)
      String fullUrl = endpointUrl;
      if (method == RemoteService.HttpMethod.GET && params != null && !params.isEmpty()) {
        StringBuilder queryBuilder = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Object> entry : params.entrySet()) {
          if (!first) {
            queryBuilder.append("&");
          }
          first = false;

          try {
            String key = URLEncoder.encode(entry.getKey(), "UTF-8");
            String value = URLEncoder.encode(entry.getValue().toString(), "UTF-8");
            queryBuilder.append(key).append("=").append(value);
          } catch (java.io.UnsupportedEncodingException e) {
            throw new IOException("URL encoding failed", e);
          }
        }

        // Append query string to URL
        String queryString = queryBuilder.toString();
        if (!queryString.isEmpty()) {
          fullUrl += (endpointUrl.contains("?") ? "&" : "?") + queryString;
        }
      }

      mCapturedRequests.offer(new CapturedRequest(fullUrl, headers, requestBodyBytes));

      try {
        Object result =
            mResults.poll(FeatureFlagManagerTest.ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        if (result == null) {
          throw new IOException("MockRemoteService timed out waiting for a result to be queued.");
        }
        if (result instanceof IOException) {
          throw (IOException) result;
        }
        if (result instanceof ServiceUnavailableException) {
          throw (ServiceUnavailableException) result;
        }
        if (result instanceof RuntimeException) { // For other test exceptions
          throw (RuntimeException) result;
        }
        if (result instanceof Error) {
          throw (Error) result;
        }
        return RemoteService.RequestResult.success((byte[]) result, endpointUrl);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("MockRemoteService interrupted.", e);
      }
    }

    public void addResponse(byte[] responseBytes) {
      mResults.offer(responseBytes);
    }

    public void addResponse(JSONObject responseJson) {
      mResults.offer(responseJson.toString().getBytes(StandardCharsets.UTF_8));
    }

    public void addError(Exception e) {
      mResults.offer(e);
    }

    public void addThrowable(Error error) {
      mResults.offer(error);
    }

    public CapturedRequest takeRequest(long timeout, TimeUnit unit) throws InterruptedException {
      return mCapturedRequests.poll(timeout, unit);
    }

    public void reset() {
      mResults.clear();
      mCapturedRequests.clear();
    }
  }

  @Before
  public void setUp() {
    mContext = ApplicationProvider.getApplicationContext();
    // MPConfig requires a context and a token (even if we override methods)
    // Create a basic MPConfig. Specific flag settings will be set via MockDelegate.
    mTestConfig = new MPConfig(new Bundle(), mContext, TEST_TOKEN);

    mMockDelegate = new MockFeatureFlagDelegate(mTestConfig);
    mMockRemoteService = new MockRemoteService();

    mFeatureFlagManager =
        new FeatureFlagManager(
            mMockDelegate, // Pass delegate directly, manager will wrap in WeakReference
            mMockRemoteService,
            new FlagsConfig(true, new JSONObject(), VariantLookupPolicy.networkOnly()));
    mPreviousLogLevel = MPLog.getLevel();
    MPLog.setLevel(MPLog.VERBOSE); // Enable verbose logging for tests
  }

  @After
  public void tearDown() {
    if (mFeatureFlagManager != null) {
      mFeatureFlagManager.shutdown();
    }
    MPLog.setLevel(mPreviousLogLevel);
  }

  // Helper method to create a valid flags JSON response string
  private String createFlagsResponseJson(Map<String, MixpanelFlagVariant> flags) {
    JSONObject flagsObject = new JSONObject();
    try {
      for (Map.Entry<String, MixpanelFlagVariant> entry : flags.entrySet()) {
        JSONObject flagDef = new JSONObject();
        flagDef.put("variant_key", entry.getValue().key);
        // Need to handle different types for value properly
        if (entry.getValue().value == null) {
          flagDef.put("variant_value", JSONObject.NULL);
        } else {
          flagDef.put("variant_value", entry.getValue().value);
        }

        // Add optional experiment parameters if they exist
        if (entry.getValue().experimentID != null) {
          flagDef.put("experiment_id", entry.getValue().experimentID);
        }
        if (entry.getValue().isExperimentActive != null) {
          flagDef.put("is_experiment_active", entry.getValue().isExperimentActive);
        }
        if (entry.getValue().isQATester != null) {
          flagDef.put("is_qa_tester", entry.getValue().isQATester);
        }

        flagsObject.put(entry.getKey(), flagDef);
      }
      return new JSONObject().put("flags", flagsObject).toString();
    } catch (JSONException e) {
      throw new RuntimeException("Error creating test JSON", e);
    }
  }

  // Helper to simulate MPConfig having specific FlagsConfig
  private void setupFlagsConfig(boolean enabled, @Nullable JSONObject context) {
    final JSONObject finalContext = (context == null) ? new JSONObject() : context;
    final FlagsConfig flagsConfig =
        new FlagsConfig(enabled, finalContext, VariantLookupPolicy.networkOnly());

    mMockDelegate.configToReturn =
        new MPConfig(new Bundle(), mContext, TEST_TOKEN) {
          @Override
          public String getEventsEndpoint() { // Ensure server URL source
            return TEST_SERVER_URL + "/track/";
          }

          @Override
          public String getFlagsEndpoint() { // Ensure server URL source
            return TEST_SERVER_URL + "/flags/";
          }
        };

    mFeatureFlagManager = new FeatureFlagManager(mMockDelegate, mMockRemoteService, flagsConfig);
  }

  // ---- Test Cases ----

  @Test
  public void testAreFlagsReady_initialState() {
    assertFalse("Features should not be ready initially", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testLoadFlags_whenDisabled_doesNotFetch() throws InterruptedException {
    setupFlagsConfig(false, null); // Flags disabled
    mFeatureFlagManager.loadFlags();

    flushAllLoopers();

    CapturedRequest request = mMockRemoteService.takeRequest(100, TimeUnit.MILLISECONDS);
    assertNull("No network request should be made when flags are disabled", request);
    assertFalse("areFeaturesReady should be false", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testLoadFlags_whenEnabled_andFetchSucceeds_flagsBecomeReady()
      throws InterruptedException {
    setupFlagsConfig(true, new JSONObject()); // Flags enabled

    Map<String, MixpanelFlagVariant> testFlags = new HashMap<>();
    testFlags.put("flag1", new MixpanelFlagVariant("v1", true));
    String responseJson = createFlagsResponseJson(testFlags);
    mMockRemoteService.addResponse(responseJson.getBytes(StandardCharsets.UTF_8));

    mFeatureFlagManager.loadFlags();

    waitForFlagsReady();
    assertTrue("Flags should become ready after successful fetch", mFeatureFlagManager.areFlagsReady());

    CapturedRequest request =
        mMockRemoteService.takeRequest(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    assertNotNull("A network request should have been made", request);
    assertTrue("Endpoint should be for flags", request.endpointUrl.split("\\?")[0].endsWith("/flags/"));
  }

  @Test
  public void testLoadFlags_whenEnabled_andFetchFails_flagsNotReady() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    mMockRemoteService.addError(new IOException("Network unavailable"));

    mFeatureFlagManager.loadFlags();

    flushAllLoopers();

    assertFalse(
        "Flags should not be ready after failed fetch", mFeatureFlagManager.areFlagsReady());
    CapturedRequest request =
        mMockRemoteService.takeRequest(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    assertNotNull("A network request should have been attempted", request);
  }

  @Test
  public void testGetVariantSync_flagsNotReady_returnsFallback() {
    setupFlagsConfig(true, null); // Enabled, but no flags loaded yet
    assertFalse(mFeatureFlagManager.areFlagsReady());

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb_key", "fb_value");
    MixpanelFlagVariant result = mFeatureFlagManager.getVariantSync("my_flag", fallback);

    assertEquals("Should return fallback key", fallback.key, result.key);
    assertEquals("Should return fallback value", fallback.value, result.value);
    assertEquals(
        MixpanelFlagVariant.Source.fallback(MixpanelFlagVariant.Source.Fallback.Reason.NOT_READY),
        result.source);
  }

  @Test
  public void testGetVariantSync_flagsReady_flagExists() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("test_flag", new MixpanelFlagVariant("variant_A", "hello"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fallback_key", "fallback_value");
    MixpanelFlagVariant result = mFeatureFlagManager.getVariantSync("test_flag", fallback);

    assertEquals("Should return actual flag key", "variant_A", result.key);
    assertEquals("Should return actual flag value", "hello", result.value);
  }

  @Test
  public void testGetVariantSync_flagsReady_flagMissing_returnsFallback()
      throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("another_flag", new MixpanelFlagVariant("variant_B", 123));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb_key_sync", "fb_value_sync");
    MixpanelFlagVariant result = mFeatureFlagManager.getVariantSync("non_existent_flag", fallback);

    assertEquals("Should return fallback key", fallback.key, result.key);
    assertEquals("Should return fallback value", fallback.value, result.value);
    assertEquals(
        MixpanelFlagVariant.Source.fallback(
            MixpanelFlagVariant.Source.Fallback.Reason.FLAG_NOT_FOUND),
        result.source);
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testGetVariant_Async_flagsReady_flagExists() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("async_flag", new MixpanelFlagVariant("v_async", true));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<MixpanelFlagVariant> resultRef = new AtomicReference<>();
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", false);

    mFeatureFlagManager.getVariant(
        "async_flag",
        fallback,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertEquals("v_async", resultRef.get().key);
    assertEquals(true, resultRef.get().value);
  }

  @Test
  public void testGetVariant_Async_flagsNotReady_fetchSucceeds() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject()); // Enabled for fetch
    assertFalse(mFeatureFlagManager.areFlagsReady());

    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put(
        "fetch_flag_async", new MixpanelFlagVariant("fetched_variant", "fetched_value"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    // No loadFlags() call here, getFeature should trigger it

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<MixpanelFlagVariant> resultRef = new AtomicReference<>();
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb_fetch", "fb_val_fetch");

    mFeatureFlagManager.getVariant(
        "fetch_flag_async",
        fallback,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS * 2, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertEquals("fetched_variant", resultRef.get().key);
    assertEquals("fetched_value", resultRef.get().value);
    assertTrue(mFeatureFlagManager.areFlagsReady());
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testTracking_getVariantSync_calledOnce() throws InterruptedException, JSONException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("track_flag_sync", new MixpanelFlagVariant("v_track_sync", "val"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    mMockDelegate.resetTrackCalls();
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("", null);
    mFeatureFlagManager.getVariantSync("track_flag_sync", fallback); // First call, should track

    // Flush loopers to process the tracking callback posted to main thread
    flushAllLoopers();

    assertTrue(
        "Track should have been called",
        mMockDelegate.trackCalledLatch.await(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    assertEquals("Track should be called once", 1, mMockDelegate.trackCalls.size());

    // Second call, should NOT track again
    mFeatureFlagManager.getVariantSync("track_flag_sync", fallback);
    flushAllLoopers();
    assertEquals("Track should still be called only once", 1, mMockDelegate.trackCalls.size());

    MockFeatureFlagDelegate.TrackCall call = mMockDelegate.trackCalls.get(0);
    assertEquals("$experiment_started", call.eventName);
    assertEquals("track_flag_sync", call.properties.getString("Experiment name"));
    assertEquals("v_track_sync", call.properties.getString("Variant name"));
    assertEquals("feature_flag", call.properties.getString("$experiment_type"));

    // Verify that timing properties are included
    assertTrue("timeLastFetched should be present", call.properties.has("timeLastFetched"));
    assertTrue("fetchLatencyMs should be present", call.properties.has("fetchLatencyMs"));

    // Verify that timing values are reasonable
    long timeLastFetched = call.properties.getLong("timeLastFetched");
    long fetchLatencyMs = call.properties.getLong("fetchLatencyMs");
    assertTrue("timeLastFetched should be positive", timeLastFetched > 0);
    assertTrue("fetchLatencyMs should be non-negative", fetchLatencyMs >= 0);
    assertTrue("fetchLatencyMs should be reasonable (< 5 seconds)", fetchLatencyMs < 5000);
  }

  @Test
  public void testGetVariant_Async_flagsNotReady_fetchFails_returnsFallback()
      throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    assertFalse(mFeatureFlagManager.areFlagsReady());

    mMockRemoteService.addError(new IOException("Simulated fetch failure"));

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<MixpanelFlagVariant> resultRef = new AtomicReference<>();
    final MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb_async_fail", "val_async_fail");

    mFeatureFlagManager.getVariant(
        "some_flag_on_fail",
        fallback,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS * 2, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertEquals(fallback.key, resultRef.get().key);
    assertEquals(fallback.value, resultRef.get().value);
    assertFalse(mFeatureFlagManager.areFlagsReady());
    assertEquals(0, mMockDelegate.trackCalls.size()); // No tracking on fallback
  }

  @Test
  public void testIsEnabledSync_flagsReady_flagExistsWithBooleanTrue() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("bool_flag_true", new MixpanelFlagVariant("enabled", true));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    boolean result = mFeatureFlagManager.isEnabledSync("bool_flag_true", false);
    assertTrue("Should return true when flag value is true", result);
  }

  @Test
  public void testIsEnabledSync_flagsReady_flagExistsWithBooleanFalse()
      throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("bool_flag_false", new MixpanelFlagVariant("disabled", false));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    boolean result = mFeatureFlagManager.isEnabledSync("bool_flag_false", true);
    assertFalse("Should return false when flag value is false", result);
  }

  @Test
  public void testIsEnabledSync_flagsReady_flagDoesNotExist_returnsFallback()
      throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("other_flag", new MixpanelFlagVariant("v1", "value"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    boolean result = mFeatureFlagManager.isEnabledSync("missing_bool_flag", true);
    assertTrue("Should return fallback value (true) when flag doesn't exist", result);

    boolean result2 = mFeatureFlagManager.isEnabledSync("missing_bool_flag", false);
    assertFalse("Should return fallback value (false) when flag doesn't exist", result2);
  }

  @Test
  public void testIsEnabledSync_flagsNotReady_returnsFallback() {
    setupFlagsConfig(true, null);
    assertFalse(mFeatureFlagManager.areFlagsReady());

    boolean result = mFeatureFlagManager.isEnabledSync("any_flag", true);
    assertTrue("Should return fallback value (true) when flags not ready", result);

    boolean result2 = mFeatureFlagManager.isEnabledSync("any_flag", false);
    assertFalse("Should return fallback value (false) when flags not ready", result2);
  }

  @Test
  public void testIsEnabledSync_flagsReady_nonBooleanValue_returnsFallback()
      throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("string_flag", new MixpanelFlagVariant("v1", "not_a_boolean"));
    serverFlags.put("number_flag", new MixpanelFlagVariant("v2", 123));
    serverFlags.put("null_flag", new MixpanelFlagVariant("v3", null));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    assertTrue(
        "String value should return fallback true",
        mFeatureFlagManager.isEnabledSync("string_flag", true));
    assertFalse(
        "String value should return fallback false",
        mFeatureFlagManager.isEnabledSync("string_flag", false));

    assertTrue(
        "Number value should return fallback true",
        mFeatureFlagManager.isEnabledSync("number_flag", true));
    assertFalse(
        "Number value should return fallback false",
        mFeatureFlagManager.isEnabledSync("number_flag", false));

    assertTrue(
        "Null value should return fallback true",
        mFeatureFlagManager.isEnabledSync("null_flag", true));
    assertFalse(
        "Null value should return fallback false",
        mFeatureFlagManager.isEnabledSync("null_flag", false));
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testIsEnabled_Async_flagsReady_booleanTrue() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("async_bool_true", new MixpanelFlagVariant("v_true", true));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<Boolean> resultRef = new AtomicReference<>();

    mFeatureFlagManager.isEnabled(
        "async_bool_true",
        false,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertTrue("Should return true for boolean true flag", resultRef.get());
  }

  @Test
  public void testIsEnabled_Async_flagsReady_booleanFalse() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("async_bool_false", new MixpanelFlagVariant("v_false", false));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<Boolean> resultRef = new AtomicReference<>();

    mFeatureFlagManager.isEnabled(
        "async_bool_false",
        true,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertFalse("Should return false for boolean false flag", resultRef.get());
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testIsEnabled_Async_flagsNotReady_fetchSucceeds() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    assertFalse(mFeatureFlagManager.areFlagsReady());

    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("fetch_bool_flag", new MixpanelFlagVariant("fetched", true));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<Boolean> resultRef = new AtomicReference<>();

    mFeatureFlagManager.isEnabled(
        "fetch_bool_flag",
        false,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS * 2, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertTrue("Should return true after successful fetch", resultRef.get());
    assertTrue(mFeatureFlagManager.areFlagsReady());
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testIsEnabled_Async_nonBooleanValue_returnsFallback() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("string_async", new MixpanelFlagVariant("v_str", "hello"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<Boolean> resultRef = new AtomicReference<>();

    mFeatureFlagManager.isEnabled(
        "string_async",
        true,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertTrue("Should return fallback (true) for non-boolean value", resultRef.get());
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testIsEnabled_Async_fetchFails_returnsFallback() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    assertFalse(mFeatureFlagManager.areFlagsReady());

    mMockRemoteService.addError(new IOException("Network error"));

    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<Boolean> resultRef = new AtomicReference<>();

    mFeatureFlagManager.isEnabled(
        "fail_flag",
        true,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();

    assertTrue(
        "Callback should complete within timeout",
        latch.await(ASYNC_TEST_TIMEOUT_MS * 2, TimeUnit.MILLISECONDS));
    assertNotNull(resultRef.get());
    assertTrue("Should return fallback (true) when fetch fails", resultRef.get());
    assertFalse(mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testConcurrentLoadFlagsCalls() throws InterruptedException {
    // Setup with flags enabled
    setupFlagsConfig(true, new JSONObject());

    // Track number of network requests made
    final AtomicInteger requestCount = new AtomicInteger(0);

    // Prepare response data
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("concurrent_flag", new MixpanelFlagVariant("test_variant", "test_value"));

    // Create a custom MockRemoteService that counts requests and introduces delay
    MockRemoteService customMockService =
        new MockRemoteService() {
          @Override
          public RemoteService.RequestResult performRequest(
              RemoteService.HttpMethod method,
              String endpointUrl,
              ProxyServerInteractor interactor,
              Map<String, Object> params,
              Map<String, String> headers,
              byte[] requestBodyBytes,
              SSLSocketFactory socketFactory)
              throws ServiceUnavailableException, IOException {
            // Count the request
            requestCount.incrementAndGet();

            // Introduce a delay to simulate network latency
            try {
              Thread.sleep(100);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }

            // Return the prepared response
            return super.performRequest(
                method, endpointUrl, interactor, params, headers, requestBodyBytes, socketFactory);
          }
        };

    // Add response to the custom mock service
    customMockService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Use reflection to set the custom mock service
    try {
      Field httpServiceField = FeatureFlagManager.class.getDeclaredField("mHttpService");
      httpServiceField.setAccessible(true);
      httpServiceField.set(mFeatureFlagManager, customMockService);
    } catch (Exception e) {
      fail("Failed to set mock http service: " + e.getMessage());
    }

    // Number of concurrent threads
    final int threadCount = 10;
    final CountDownLatch startLatch = new CountDownLatch(1);
    final CountDownLatch completionLatch = new CountDownLatch(threadCount);
    final List<Thread> threads = new ArrayList<>();
    final AtomicInteger successCount = new AtomicInteger(0);

    // Create multiple threads that will call loadFlags concurrently
    for (int i = 0; i < threadCount; i++) {
      Thread thread =
          new Thread(
              () -> {
                try {
                  // Wait for signal to start all threads simultaneously
                  startLatch.await();
                  // Call loadFlags
                  mFeatureFlagManager.loadFlags();
                  successCount.incrementAndGet();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                } finally {
                  completionLatch.countDown();
                }
              });
      threads.add(thread);
      thread.start();
    }

    // Start all threads at the same time
    startLatch.countDown();

    // Wait for all threads to complete
    assertTrue(
        "All threads should complete within timeout",
        completionLatch.await(5000, TimeUnit.MILLISECONDS));

    // Flush loopers to process all handler messages
    flushAllLoopers();

    // Verify results
    assertEquals("All threads should have completed successfully", threadCount, successCount.get());

    // Only one network request should have been made despite multiple concurrent calls
    // This verifies that loadFlags properly handles concurrent calls
    assertEquals(
        "Should only make one network request for concurrent loadFlags calls",
        1,
        requestCount.get());

    // Verify flags are ready
    assertTrue("Flags should be ready after concurrent loads", mFeatureFlagManager.areFlagsReady());

    // Test accessing the flag synchronously
    MixpanelFlagVariant variant =
        mFeatureFlagManager.getVariantSync("concurrent_flag", new MixpanelFlagVariant("default"));
    assertNotNull("Flag variant should not be null", variant);
    assertEquals("test_variant", variant.key);
    assertEquals("test_value", variant.value);
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testConcurrentGetVariantCalls_whenFlagsNotReady() throws InterruptedException {
    // Setup with flags enabled
    setupFlagsConfig(true, new JSONObject());

    // Prepare response data that will be delayed
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("concurrent_get_flag1", new MixpanelFlagVariant("variant1", "value1"));
    serverFlags.put("concurrent_get_flag2", new MixpanelFlagVariant("variant2", "value2"));
    serverFlags.put("concurrent_get_flag3", new MixpanelFlagVariant("variant3", "value3"));

    // Create a mock service that introduces significant delay to simulate slow network
    final AtomicInteger requestCount = new AtomicInteger(0);
    MockRemoteService delayedMockService =
        new MockRemoteService() {
          @Override
          public RemoteService.RequestResult performRequest(
              RemoteService.HttpMethod method,
              String endpointUrl,
              ProxyServerInteractor interactor,
              Map<String, Object> params,
              Map<String, String> headers,
              byte[] requestBodyBytes,
              SSLSocketFactory socketFactory)
              throws ServiceUnavailableException, IOException {
            requestCount.incrementAndGet();
            // Introduce significant delay to ensure getVariant calls happen before flags are ready
            try {
              Thread.sleep(500);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            return super.performRequest(
                method, endpointUrl, interactor, params, headers, requestBodyBytes, socketFactory);
          }
        };

    // Add response to the mock service
    delayedMockService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Use reflection to set the custom mock service
    try {
      Field httpServiceField = FeatureFlagManager.class.getDeclaredField("mHttpService");
      httpServiceField.setAccessible(true);
      httpServiceField.set(mFeatureFlagManager, delayedMockService);
    } catch (Exception e) {
      fail("Failed to set mock http service: " + e.getMessage());
    }

    // Trigger loadFlags which will be delayed
    mFeatureFlagManager.loadFlags();

    // Verify flags are not ready yet
    assertFalse(
        "Flags should not be ready immediately after loadFlags",
        mFeatureFlagManager.areFlagsReady());

    // Number of concurrent threads calling getVariant
    final int threadCount = 20;
    final CountDownLatch startLatch = new CountDownLatch(1);
    final CountDownLatch completionLatch = new CountDownLatch(threadCount);
    final List<Thread> threads = new ArrayList<>();
    final Map<Integer, MixpanelFlagVariant> results =
        Collections.synchronizedMap(new HashMap<>());
    final AtomicInteger successCount = new AtomicInteger(0);

    // Create multiple threads that will call getVariant concurrently while flags are loading
    for (int i = 0; i < threadCount; i++) {
      final int threadIndex = i;
      final String flagName =
          "concurrent_get_flag" + ((i % 3) + 1); // Rotate through 3 different flags
      final MixpanelFlagVariant fallback =
          new MixpanelFlagVariant("fallback" + threadIndex, "fallback_value" + threadIndex);

      Thread thread =
          new Thread(
              () -> {
                try {
                  // Wait for signal to start all threads simultaneously
                  startLatch.await();

                  // Use async getVariant with callback
                  final CountDownLatch variantLatch = new CountDownLatch(1);
                  final AtomicReference<MixpanelFlagVariant> variantRef = new AtomicReference<>();

                  mFeatureFlagManager.getVariant(
                      flagName,
                      fallback,
                      variant -> {
                        variantRef.set(variant);
                        variantLatch.countDown();
                      });

                  // Wait for callback
                  if (variantLatch.await(5000, TimeUnit.MILLISECONDS)) {
                    results.put(threadIndex, variantRef.get());
                    successCount.incrementAndGet();
                  }
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                } finally {
                  completionLatch.countDown();
                }
              });
      threads.add(thread);
      thread.start();
    }

    // Start all threads at the same time (while flags are still loading)
    startLatch.countDown();

    // Flush loopers repeatedly to drive async processing
    for (int i = 0; i < 20; i++) {
      flushAllLoopers();
      if (completionLatch.getCount() == 0) break;
    }

    // Wait for all threads to complete
    assertTrue(
        "All threads should complete within timeout",
        completionLatch.await(10000, TimeUnit.MILLISECONDS));

    // Verify results
    assertEquals("All threads should have completed successfully", threadCount, successCount.get());

    // Only one network request should have been made
    assertEquals("Should only make one network request", 1, requestCount.get());

    // Verify flags are now ready
    assertTrue(
        "Flags should be ready after all getVariant calls complete",
        mFeatureFlagManager.areFlagsReady());

    // Verify all threads got the correct values (not fallbacks)
    for (int i = 0; i < threadCount; i++) {
      MixpanelFlagVariant result = results.get(i);
      assertNotNull("Thread " + i + " should have a result", result);

      int flagIndex = (i % 3) + 1;
      String expectedKey = "variant" + flagIndex;
      String expectedValue = "value" + flagIndex;

      assertEquals("Thread " + i + " should have correct variant key", expectedKey, result.key);
      assertEquals(
          "Thread " + i + " should have correct variant value", expectedValue, result.value);

      // Verify it's not the fallback
      assertNotEquals("Thread " + i + " should not have fallback key", "fallback" + i, result.key);
    }
  }

  @Test
  public void testRequestBodyConstructionperformFetchRequest()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Setup with flags enabled and specific context data
    JSONObject contextData = new JSONObject();
    contextData.put("$os", "Android");
    contextData.put("$os_version", "13");
    contextData.put("custom_property", "test_value");
    setupFlagsConfig(true, contextData);

    // Set distinct ID for the request
    mMockDelegate.distinctIdToReturn = "test_user_123";

    // Create response data
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("test_flag", new MixpanelFlagVariant("variant_a", "value_a"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger loadFlags to initiate the request
    mFeatureFlagManager.loadFlags();

    // Capture the request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    assertNotNull("Request should have been made", capturedRequest);

    // Verify the endpoint URL
    assertTrue(
        "URL should contain /flags endpoint", capturedRequest.endpointUrl.contains("/flags"));

    // Parse and verify the query parameters (GET request)
    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    assertNotNull("Query parameters should be present", queryParams);

    // Verify context is included in query parameters
    assertTrue("Request should contain context parameter", queryParams.containsKey("context"));
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Verify distinct_id is in the context
    assertTrue("Context should contain distinct_id", requestContext.has("distinct_id"));
    assertEquals(
        "Context should contain correct distinct_id",
        "test_user_123",
        requestContext.getString("distinct_id"));

    // Verify device_id is in the context
    assertTrue("Context should contain device_id", requestContext.has("device_id"));
    assertEquals(
        "Context should contain correct device_id",
        "test_anonymous_id",
        requestContext.getString("device_id"));

    // Verify the context contains the expected properties from FlagsConfig
    assertEquals("Context should contain $os", "Android", requestContext.getString("$os"));
    assertEquals(
        "Context should contain $os_version", "13", requestContext.getString("$os_version"));
    assertEquals(
        "Context should contain custom_property",
        "test_value",
        requestContext.getString("custom_property"));

    // Verify the new query parameters are included
    assertTrue("Request should contain token parameter", queryParams.containsKey("token"));
    assertEquals("Token should match", TEST_TOKEN, queryParams.get("token"));

    assertTrue("Request should contain mp_lib parameter", queryParams.containsKey("mp_lib"));
    assertEquals("mp_lib should be android", "android", queryParams.get("mp_lib"));

    assertTrue("Request should contain $lib_version parameter", queryParams.containsKey("$lib_version"));
    assertNotNull("$lib_version should not be null", queryParams.get("$lib_version"));

    // Verify headers
    assertNotNull("Request should have headers", capturedRequest.headers);
    assertTrue("Request should have Authorization header", capturedRequest.headers.containsKey("Authorization"));
    assertFalse("GET request should not have Content-Type header", capturedRequest.headers.containsKey("Content-Type"));

    // Wait for flags to be ready
    waitForFlagsReady();
    assertTrue("Flags should be ready", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testRequestBodyConstruction_withNullContext()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Setup with flags enabled but null context
    setupFlagsConfig(true, null);

    // Set distinct ID and anonymous ID
    mMockDelegate.distinctIdToReturn = "user_456";
    mMockDelegate.anonymousIdToReturn = "device_789";

    // Create response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("flag", new MixpanelFlagVariant("v", "val"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger request
    mFeatureFlagManager.loadFlags();

    // Capture request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    assertNotNull("Request should have been made", capturedRequest);

    // Parse query parameters (GET request)
    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    assertNotNull("Query parameters should be present", queryParams);

    // Verify context exists in query parameters
    assertTrue("Request should contain context parameter", queryParams.containsKey("context"));
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Verify distinct_id is in context
    assertEquals(
        "Context should contain correct distinct_id",
        "user_456",
        requestContext.getString("distinct_id"));

    // Verify device_id is in context
    assertTrue("Context should contain device_id", requestContext.has("device_id"));
    assertEquals(
        "Context should contain correct device_id",
        "device_789",
        requestContext.getString("device_id"));

    // When FlagsConfig context is null, the context object should only contain distinct_id and
    // device_id
    assertEquals(
        "Context should only contain distinct_id and device_id when FlagsConfig context is null",
        2,
        requestContext.length());
  }

  @Test
  public void testRequestBodyConstruction_withEmptyDistinctId()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Setup with flags enabled
    setupFlagsConfig(true, new JSONObject());

    // Set empty distinct ID
    mMockDelegate.distinctIdToReturn = "";
    mMockDelegate.anonymousIdToReturn = "device_empty_test";

    // Create response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("flag", new MixpanelFlagVariant("v", "val"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger request
    mFeatureFlagManager.loadFlags();

    // Capture request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    assertNotNull("Request should have been made", capturedRequest);

    // Parse query parameters (GET request)
    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    assertNotNull("Query parameters should be present", queryParams);

    // Verify context exists in query parameters
    assertTrue("Request should contain context parameter", queryParams.containsKey("context"));
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Verify distinct_id is included in context even when empty
    assertTrue("Context should contain distinct_id field", requestContext.has("distinct_id"));
    assertEquals(
        "Context should contain empty distinct_id", "", requestContext.getString("distinct_id"));

    // Verify device_id is included in context
    assertTrue("Context should contain device_id field", requestContext.has("device_id"));
    assertEquals(
        "Context should contain correct device_id",
        "device_empty_test",
        requestContext.getString("device_id"));
  }

  @Test
  public void testFlagsConfigContextUsage_initialContext()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Test that initial context from FlagsConfig is properly used
    JSONObject initialContext = new JSONObject();
    initialContext.put("app_version", "1.0.0");
    initialContext.put("platform", "Android");
    initialContext.put("custom_prop", "initial_value");

    setupFlagsConfig(true, initialContext);

    // Create response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("test_flag", new MixpanelFlagVariant("v1", "value1"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger request
    mFeatureFlagManager.loadFlags();

    // Capture and verify request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    assertNotNull("Request should have been made", capturedRequest);

    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Verify all initial context properties are included
    assertEquals(
        "app_version should be preserved", "1.0.0", requestContext.getString("app_version"));
    assertEquals("platform should be preserved", "Android", requestContext.getString("platform"));
    assertEquals(
        "custom_prop should be preserved",
        "initial_value",
        requestContext.getString("custom_prop"));

    // Verify distinct_id is added to context
    assertTrue("distinct_id should be added to context", requestContext.has("distinct_id"));
  }

  @Test
  public void testFlagsConfigContextUsage_contextMerging()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Test that distinct_id doesn't override existing context properties
    JSONObject initialContext = new JSONObject();
    initialContext.put("distinct_id", "should_be_overridden"); // This should be overridden
    initialContext.put("user_type", "premium");
    initialContext.put("$os", "Android");

    setupFlagsConfig(true, initialContext);

    // Set a different distinct_id via delegate
    mMockDelegate.distinctIdToReturn = "actual_distinct_id";

    // Create response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("flag", new MixpanelFlagVariant("v", "val"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger request
    mFeatureFlagManager.loadFlags();

    // Capture and verify request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Verify distinct_id from delegate overrides the one in initial context
    assertEquals(
        "distinct_id should be from delegate, not initial context",
        "actual_distinct_id",
        requestContext.getString("distinct_id"));

    // Verify other properties are preserved
    assertEquals("user_type should be preserved", "premium", requestContext.getString("user_type"));
    assertEquals("$os should be preserved", "Android", requestContext.getString("$os"));
  }

  @Test
  public void testFlagsConfigContextUsage_emptyContext()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Test behavior with empty context object
    JSONObject emptyContext = new JSONObject();
    setupFlagsConfig(true, emptyContext);

    mMockDelegate.distinctIdToReturn = "test_user";

    // Create response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("flag", new MixpanelFlagVariant("v", "val"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger request
    mFeatureFlagManager.loadFlags();

    // Capture and verify request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Context should only contain distinct_id and device_id when initial context is empty
    assertEquals(
        "Context should only contain distinct_id and device_id", 2, requestContext.length());
    assertEquals(
        "distinct_id should be present", "test_user", requestContext.getString("distinct_id"));
    assertTrue("device_id should be present", requestContext.has("device_id"));
    assertEquals(
        "device_id should be present", "test_anonymous_id", requestContext.getString("device_id"));
  }

  @Test
  public void testFlagsConfigContextUsage_complexNestedContext()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Test that complex nested objects in context are preserved
    JSONObject nestedObj = new JSONObject();
    nestedObj.put("city", "San Francisco");
    nestedObj.put("country", "USA");

    JSONObject initialContext = new JSONObject();
    initialContext.put("location", nestedObj);
    initialContext.put("features_enabled", new JSONArray().put("feature1").put("feature2"));
    initialContext.put("is_beta", true);
    initialContext.put("score", 95.5);

    setupFlagsConfig(true, initialContext);

    // Create response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("flag", new MixpanelFlagVariant("v", "val"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger request
    mFeatureFlagManager.loadFlags();

    // Capture and verify request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Verify complex nested structures are preserved
    JSONObject locationInRequest = requestContext.getJSONObject("location");
    assertEquals("city should be preserved", "San Francisco", locationInRequest.getString("city"));
    assertEquals("country should be preserved", "USA", locationInRequest.getString("country"));

    JSONArray featuresInRequest = requestContext.getJSONArray("features_enabled");
    assertEquals("features array length should be preserved", 2, featuresInRequest.length());
    assertEquals("feature1 should be preserved", "feature1", featuresInRequest.getString(0));
    assertEquals("feature2 should be preserved", "feature2", featuresInRequest.getString(1));

    assertTrue("is_beta should be preserved", requestContext.getBoolean("is_beta"));
    assertEquals("score should be preserved", 95.5, requestContext.getDouble("score"), 0.001);

    // And distinct_id should still be added
    assertTrue("distinct_id should be added", requestContext.has("distinct_id"));
  }

  @Test
  public void testFlagsConfigContextUsage_specialCharactersInContext()
      throws InterruptedException, JSONException, UnsupportedEncodingException {
    // Test that special characters and unicode in context are handled properly
    JSONObject initialContext = new JSONObject();
    initialContext.put("emoji", "\uD83D\uDE80\uD83C\uDF89");
    initialContext.put("special_chars", "!@#$%^&*()_+-=[]{}|;':\",./<>?");
    initialContext.put("unicode", "\u4f60\u597d\u4e16\u754c");
    initialContext.put("newline", "line1\nline2");

    setupFlagsConfig(true, initialContext);

    // Create response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("flag", new MixpanelFlagVariant("v", "val"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger request
    mFeatureFlagManager.loadFlags();

    // Capture and verify request
    CapturedRequest capturedRequest = mMockRemoteService.takeRequest(1000, TimeUnit.MILLISECONDS);
    Map<String, String> queryParams = capturedRequest.getQueryParameters();
    JSONObject requestContext = capturedRequest.getContextFromQueryParams();
    assertNotNull("Context should be valid JSON", requestContext);

    // Verify special characters are preserved correctly
    assertEquals("emoji should be preserved", "\uD83D\uDE80\uD83C\uDF89", requestContext.getString("emoji"));
    assertEquals(
        "special_chars should be preserved",
        "!@#$%^&*()_+-=[]{}|;':\",./<>?",
        requestContext.getString("special_chars"));
    assertEquals("unicode should be preserved", "\u4f60\u597d\u4e16\u754c", requestContext.getString("unicode"));
    assertEquals(
        "newline should be preserved", "line1\nline2", requestContext.getString("newline"));
  }

  @Test
  public void testUninitializedTimingState() throws InterruptedException, JSONException {
    // Test that timing properties are not included before any fetch has occurred
    setupFlagsConfig(true, null);

    // Mock a flag that's already cached (no fetch needed)
    Map<String, MixpanelFlagVariant> cachedFlags = new HashMap<>();
    cachedFlags.put("cached_flag", new MixpanelFlagVariant("variant1", "value1"));

    // Create response for first fetch
    mMockRemoteService.addResponse(
        createFlagsResponseJson(cachedFlags).getBytes(StandardCharsets.UTF_8));

    // Trigger the fetch
    mFeatureFlagManager.loadFlags();

    // Wait for flags to be ready
    waitForFlagsReady();
    assertTrue("Flags should be ready after fetch", mFeatureFlagManager.areFlagsReady());

    // Set up tracking latch
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);

    // First time getting variant triggers tracking (flags are now ready)
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("default", "defaultValue");
    MixpanelFlagVariant variant = mFeatureFlagManager.getVariantSync("cached_flag", fallback);

    // Flush loopers for tracking callback
    flushAllLoopers();

    // Wait for tracking
    assertTrue("Track should be called", mMockDelegate.trackCalledLatch.await(2, TimeUnit.SECONDS));

    // Verify the first tracking call has timing properties
    MockFeatureFlagDelegate.TrackCall firstCall = mMockDelegate.trackCalls.get(0);
    assertEquals("$experiment_started", firstCall.eventName);

    // After first fetch, timing should be present
    assertTrue(
        "timeLastFetched should be present after fetch",
        firstCall.properties.has("timeLastFetched"));
    assertTrue(
        "fetchLatencyMs should be present after fetch", firstCall.properties.has("fetchLatencyMs"));

    // Values should be valid (not -1 which indicates never fetched)
    long timeLastFetched = firstCall.properties.getLong("timeLastFetched");
    long fetchLatencyMs = firstCall.properties.getLong("fetchLatencyMs");
    assertTrue("timeLastFetched should be positive after fetch", timeLastFetched > 0);
    assertTrue("fetchLatencyMs should be non-negative after fetch", fetchLatencyMs >= 0);
  }

  @Test
  public void testConcurrentFetchTimingUpdates() throws InterruptedException {
    // Test that concurrent fetches don't cause race conditions in timing updates
    setupFlagsConfig(true, null);

    final int CONCURRENT_FETCHES = 5;
    final CountDownLatch startLatch = new CountDownLatch(1);
    final CountDownLatch completeLatch = new CountDownLatch(CONCURRENT_FETCHES);
    final List<Exception> exceptions = Collections.synchronizedList(new ArrayList<>());

    // Prepare multiple responses
    for (int i = 0; i < CONCURRENT_FETCHES; i++) {
      Map<String, MixpanelFlagVariant> flags = new HashMap<>();
      flags.put("flag_" + i, new MixpanelFlagVariant("variant_" + i, "value_" + i));
      mMockRemoteService.addResponse(
          createFlagsResponseJson(flags).getBytes(StandardCharsets.UTF_8));
    }

    // Start multiple threads that will trigger fetches
    for (int i = 0; i < CONCURRENT_FETCHES; i++) {
      final int threadId = i;
      new Thread(
              () -> {
                try {
                  startLatch.await(); // Wait for all threads to be ready

                  // Each thread triggers a fetch by getting a different flag
                  MixpanelFlagVariant fallback =
                      new MixpanelFlagVariant("fallback_" + threadId, "fb_value_" + threadId);
                  MixpanelFlagVariant variant =
                      mFeatureFlagManager.getVariantSync("flag_" + threadId, fallback);

                  // Verify variant is either the exact fallback or a real flag with correct data
                  if (variant == fallback) {
                    assertEquals("Fallback key should match",
                        "fallback_" + threadId, variant.key);
                  } else {
                    assertEquals("Real flag key should match",
                        "variant_" + threadId, variant.key);
                    assertEquals("Real flag value should match",
                        "value_" + threadId, variant.value);
                  }
                } catch (Exception e) {
                  exceptions.add(e);
                } finally {
                  completeLatch.countDown();
                }
              })
          .start();
    }

    // Start all threads simultaneously
    startLatch.countDown();

    // Wait for all threads to complete
    assertTrue("All threads should complete", completeLatch.await(10, TimeUnit.SECONDS));

    // Verify no exceptions occurred
    assertTrue(
        "No exceptions should occur during concurrent access: " + exceptions, exceptions.isEmpty());

    // Flush loopers for tracking
    flushAllLoopers();

    // Verify that tracking calls have consistent timing data
    for (MockFeatureFlagDelegate.TrackCall call : mMockDelegate.trackCalls) {
      if ("$experiment_started".equals(call.eventName)) {
        try {
          // Each tracking call should have valid timing
          if (call.properties.has("timeLastFetched")) {
            long time = call.properties.getLong("timeLastFetched");
            long latency = call.properties.getLong("fetchLatencyMs");

            assertTrue("Time should be positive", time > 0);
            assertTrue("Latency should be non-negative", latency >= 0);
            assertTrue("Latency should be reasonable", latency < 60000); // Max is 60 seconds
          }
        } catch (JSONException e) {
          fail("Failed to read timing properties: " + e.getMessage());
        }
      }
    }
  }

  @Test
  public void testClockChangeProtection() throws InterruptedException, JSONException {
    // Test that negative latency due to clock changes is handled properly
    setupFlagsConfig(true, null);

    // Create response
    Map<String, MixpanelFlagVariant> flags = new HashMap<>();
    flags.put("test_flag", new MixpanelFlagVariant("variant", "value"));
    mMockRemoteService.addResponse(createFlagsResponseJson(flags).getBytes(StandardCharsets.UTF_8));

    // Trigger the fetch
    mFeatureFlagManager.loadFlags();

    // Wait for flags to be ready
    waitForFlagsReady();
    assertTrue("Flags should be ready after fetch", mFeatureFlagManager.areFlagsReady());

    // Track when we expect tracking to be called
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);

    // Get variant with flags ready, should trigger tracking
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fallback", "value");
    MixpanelFlagVariant variant = mFeatureFlagManager.getVariantSync("test_flag", fallback);
    assertNotNull(variant);

    // Flush loopers for tracking callback
    flushAllLoopers();

    // Wait for tracking
    assertTrue("Track should be called", mMockDelegate.trackCalledLatch.await(2, TimeUnit.SECONDS));

    // Verify tracking data
    MockFeatureFlagDelegate.TrackCall call = mMockDelegate.trackCalls.get(0);
    assertEquals("$experiment_started", call.eventName);

    // Timing should be present and valid
    assertTrue("timeLastFetched should be present", call.properties.has("timeLastFetched"));
    assertTrue("fetchLatencyMs should be present", call.properties.has("fetchLatencyMs"));

    long fetchLatencyMs = call.properties.getLong("fetchLatencyMs");

    // Key assertion: latency should never be negative (protected by Math.max(0, ...))
    assertTrue("fetchLatencyMs should never be negative", fetchLatencyMs >= 0);

    // Also verify it's capped at maximum (60 seconds)
    assertTrue("fetchLatencyMs should be capped at 60 seconds", fetchLatencyMs <= 60000);
  }

  @Test
  @Ignore("TODO: requires emulator — async callback timing differs under Robolectric")
  public void testTimingUpperBoundValidation() throws InterruptedException, JSONException {
    // Test that extremely long fetch times are capped at reasonable maximum
    setupFlagsConfig(true, null);

    // Add a slow response (simulated by adding delay in mock)
    Map<String, MixpanelFlagVariant> flags = new HashMap<>();
    flags.put("slow_flag", new MixpanelFlagVariant("variant", "value"));

    // Add response with simulated delay
    mMockRemoteService.addResponse(createFlagsResponseJson(flags).getBytes(StandardCharsets.UTF_8));

    // Trigger the fetch
    mFeatureFlagManager.loadFlags();

    // Wait for flags to be ready
    waitForFlagsReady();
    assertTrue("Flags should be ready after fetch", mFeatureFlagManager.areFlagsReady());

    // Track when tracking is called
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);

    // Get variant with flags ready, should trigger tracking
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fallback", "value");
    MixpanelFlagVariant variant = mFeatureFlagManager.getVariantSync("slow_flag", fallback);
    assertNotNull(variant);

    // Flush loopers for tracking callback
    flushAllLoopers();

    // Wait for tracking
    assertTrue("Track should be called", mMockDelegate.trackCalledLatch.await(5, TimeUnit.SECONDS));

    // Verify tracking data
    MockFeatureFlagDelegate.TrackCall call = mMockDelegate.trackCalls.get(0);
    assertEquals("$experiment_started", call.eventName);

    long fetchLatencyMs = call.properties.getLong("fetchLatencyMs");

    // Verify latency is within bounds
    assertTrue("fetchLatencyMs should be non-negative", fetchLatencyMs >= 0);
    assertTrue("fetchLatencyMs should be capped at 60 seconds", fetchLatencyMs <= 60000);

    // In practice, our test should complete much faster
    assertTrue("Test fetch should be fast in practice", fetchLatencyMs < 5000);
  }

  @Test
  public void testOptionalParametersInTracking_WithAllFields_ShouldIncludeInProperties() throws Exception {
    // Create flag variant with all experiment parameters
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("test_tracking_flag", new MixpanelFlagVariant("variant_c", "tracking_value", "exp_789", true, true));

    mMockRemoteService.addResponse(createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();

    // Wait for flags to be ready
    waitForFlagsReady();
    assertTrue("Flags should be ready", mFeatureFlagManager.areFlagsReady());

    // Setup tracking expectation
    mMockDelegate.resetTrackCalls();
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);

    // Get variant to trigger tracking
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fallback", "fallback_value");
    mFeatureFlagManager.getVariantSync("test_tracking_flag", fallback);

    // Flush loopers for tracking callback
    flushAllLoopers();

    // Wait for tracking call
    assertTrue("Track should be called", mMockDelegate.trackCalledLatch.await(5, TimeUnit.SECONDS));
    assertEquals("Track should be called exactly once", 1, mMockDelegate.trackCalls.size());

    // Verify tracking properties include optional parameters
    MockFeatureFlagDelegate.TrackCall call = mMockDelegate.trackCalls.get(0);
    assertEquals("ExperimentID should be included", "exp_789", call.properties.getString("$experiment_id"));
    assertTrue("IsExperimentActive should be included", call.properties.getBoolean("$is_experiment_active"));
    assertTrue("IsQATester should be included", call.properties.getBoolean("$is_qa_tester"));
  }

  // ---- SDK-448: OpenFeature provider marker on $experiment_started ----

  @Test
  public void testGetVariantSync_openFeatureProviderFallbackKey_tagsExposure() throws Exception {
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("of_flag", new MixpanelFlagVariant("variant_of", "of_value"));
    mMockRemoteService.addResponse(createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue("Flags should be ready", mFeatureFlagManager.areFlagsReady());

    mMockDelegate.resetTrackCalls();
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);

    // The literal is spelled out on purpose: it is the cross-SDK contract with the provider.
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("$openfeature_provider", "default");
    MixpanelFlagVariant result = mFeatureFlagManager.getVariantSync("of_flag", fallback);
    assertEquals("variant_of", result.key);
    assertEquals("of_value", result.value);

    flushAllLoopers();

    assertTrue("Track should be called", mMockDelegate.trackCalledLatch.await(5, TimeUnit.SECONDS));
    assertEquals("Track should be called exactly once", 1, mMockDelegate.trackCalls.size());
    MockFeatureFlagDelegate.TrackCall call = mMockDelegate.trackCalls.get(0);
    assertEquals("$experiment_started", call.eventName);
    assertEquals("variant_of", call.properties.getString("Variant name"));
    assertTrue(
        "$openfeature_provider should be true",
        call.properties.getBoolean("$openfeature_provider"));
  }

  @Test
  public void testGetVariantSync_regularFallbackKey_doesNotTagExposure() throws Exception {
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("direct_flag", new MixpanelFlagVariant("variant_direct", "direct_value"));
    mMockRemoteService.addResponse(createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue("Flags should be ready", mFeatureFlagManager.areFlagsReady());

    mMockDelegate.resetTrackCalls();
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fallback", "fallback_value");
    mFeatureFlagManager.getVariantSync("direct_flag", fallback);

    flushAllLoopers();

    assertTrue("Track should be called", mMockDelegate.trackCalledLatch.await(5, TimeUnit.SECONDS));
    assertEquals("Track should be called exactly once", 1, mMockDelegate.trackCalls.size());
    MockFeatureFlagDelegate.TrackCall call = mMockDelegate.trackCalls.get(0);
    assertEquals("$experiment_started", call.eventName);
    assertFalse(
        "$openfeature_provider should be absent for direct calls",
        call.properties.has("$openfeature_provider"));
  }

  @Test
  public void testGetVariantSync_openFeatureProviderFallbackKey_flagMissing_noExposure()
      throws Exception {
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("other_flag", new MixpanelFlagVariant("variant_other", "other_value"));
    mMockRemoteService.addResponse(createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue("Flags should be ready", mFeatureFlagManager.areFlagsReady());

    mMockDelegate.resetTrackCalls();

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("$openfeature_provider", "default");
    MixpanelFlagVariant result = mFeatureFlagManager.getVariantSync("missing_flag", fallback);

    flushAllLoopers();

    assertEquals("Should return fallback key", "$openfeature_provider", result.key);
    assertEquals("Should return fallback value", "default", result.value);
    assertEquals(
        MixpanelFlagVariant.Source.fallback(
            MixpanelFlagVariant.Source.Fallback.Reason.FLAG_NOT_FOUND),
        result.source);
    assertEquals("No exposure should be tracked", 0, mMockDelegate.trackCalls.size());
  }

  @Test
  public void testGetVariantSync_openFeatureProviderFallbackKey_flagsNotReady_noExposure() {
    setupFlagsConfig(true, null); // Enabled, but no flags loaded yet
    assertFalse(mFeatureFlagManager.areFlagsReady());
    mMockDelegate.resetTrackCalls();

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("$openfeature_provider", "default");
    MixpanelFlagVariant result = mFeatureFlagManager.getVariantSync("my_flag", fallback);

    flushAllLoopers();

    assertEquals("Should return fallback key", "$openfeature_provider", result.key);
    assertEquals("Should return fallback value", "default", result.value);
    assertEquals(
        MixpanelFlagVariant.Source.fallback(MixpanelFlagVariant.Source.Fallback.Reason.NOT_READY),
        result.source);
    assertEquals("No exposure should be tracked", 0, mMockDelegate.trackCalls.size());
  }

  // ---- Coverage Tests for performFetchRequest response parsing paths ----

  @Test
  public void testFetchWithNullResponseBytes() throws InterruptedException {
    // When performRequest returns null bytes, the error path in performFetchRequest should fire
    setupFlagsConfig(true, new JSONObject());

    // Create a custom mock that returns null response bytes
    MockRemoteService nullResponseService = new MockRemoteService() {
      @Override
      public RemoteService.RequestResult performRequest(
          RemoteService.HttpMethod method,
          String endpointUrl,
          ProxyServerInteractor interactor,
          Map<String, Object> params,
          Map<String, String> headers,
          byte[] requestBodyBytes,
          SSLSocketFactory socketFactory)
          throws ServiceUnavailableException, IOException {
        // Capture the request for verification
        super.addResponse("placeholder".getBytes(StandardCharsets.UTF_8));
        super.performRequest(method, endpointUrl, interactor, params, headers, requestBodyBytes, socketFactory);
        // Return a result with null bytes
        return RemoteService.RequestResult.success(null, endpointUrl);
      }
    };

    // Replace the http service via reflection
    try {
      Field httpServiceField = FeatureFlagManager.class.getDeclaredField("mHttpService");
      httpServiceField.setAccessible(true);
      httpServiceField.set(mFeatureFlagManager, nullResponseService);
    } catch (Exception e) {
      fail("Failed to set mock http service: " + e.getMessage());
    }

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    assertFalse("Flags should not be ready after null response bytes", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testFetchWithErrorInResponse() throws InterruptedException {
    // When the server returns a JSON response with an "error" key, the error path should fire
    setupFlagsConfig(true, new JSONObject());

    JSONObject errorResponse = new JSONObject();
    try {
      errorResponse.put("error", "Invalid token");
    } catch (JSONException e) {
      fail("Failed to create test JSON");
    }
    mMockRemoteService.addResponse(errorResponse);

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    CapturedRequest request = mMockRemoteService.takeRequest(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    assertNotNull("A network request should have been made", request);
    assertFalse("Flags should not be ready after error response", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testFetchWithMalformedJsonResponse() throws InterruptedException {
    // When the server returns invalid JSON, the JSONException path should fire
    setupFlagsConfig(true, new JSONObject());

    String malformedJson = "this is not valid json {{{";
    mMockRemoteService.addResponse(malformedJson.getBytes(StandardCharsets.UTF_8));

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    CapturedRequest request = mMockRemoteService.takeRequest(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    assertNotNull("A network request should have been made", request);
    assertFalse("Flags should not be ready after malformed JSON response", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testFetchWithServiceUnavailableException() throws InterruptedException {
    // When performRequest throws ServiceUnavailableException, the catch path should fire
    setupFlagsConfig(true, new JSONObject());

    mMockRemoteService.addError(
        new RemoteService.ServiceUnavailableException("Service Unavailable", "30"));

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    CapturedRequest request = mMockRemoteService.takeRequest(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    assertNotNull("A network request should have been made", request);
    assertFalse("Flags should not be ready after ServiceUnavailableException", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testFetchWithIOException() throws InterruptedException {
    // This overlaps with testLoadFlags_whenEnabled_andFetchFails_flagsNotReady
    // but explicitly tests the IOException catch path with a specific message
    setupFlagsConfig(true, new JSONObject());

    mMockRemoteService.addError(new IOException("Connection reset by peer"));

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    CapturedRequest request = mMockRemoteService.takeRequest(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    assertNotNull("A network request should have been made", request);
    assertFalse("Flags should not be ready after IOException", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testFetchWithNullDistinctId() throws InterruptedException {
    // When delegate returns null distinctId, performFetchRequest should early-return
    setupFlagsConfig(true, new JSONObject());
    mMockDelegate.distinctIdToReturn = null;

    // We still need a response queued to avoid the mock timing out on other code paths,
    // but the request should never be made because of the null distinctId early return
    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    // No network request should be captured since we return early before making the request
    CapturedRequest request = mMockRemoteService.takeRequest(500, TimeUnit.MILLISECONDS);
    assertNull("No network request should be made when distinctId is null", request);
    assertFalse("Flags should not be ready when distinctId is null", mFeatureFlagManager.areFlagsReady());
  }

  // ---- Coverage Tests for performTrackingDelegateCall with null delegate ----

  @Test
  public void testTrackingDelegateCallWithNullDelegate() throws InterruptedException {
    // First, load flags successfully
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("track_null_delegate_flag", new MixpanelFlagVariant("variant_x", "value_x"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue("Flags should be ready", mFeatureFlagManager.areFlagsReady());

    // Now weaken the delegate reference by clearing it via reflection
    try {
      Field delegateField = FeatureFlagManager.class.getDeclaredField("mDelegate");
      delegateField.setAccessible(true);
      java.lang.ref.WeakReference<?> weakRef =
          (java.lang.ref.WeakReference<?>) delegateField.get(mFeatureFlagManager);

      // We can't directly clear a WeakReference, but we can replace it with one that holds null
      Field mDelegateField = FeatureFlagManager.class.getDeclaredField("mDelegate");
      mDelegateField.setAccessible(true);
      mDelegateField.set(mFeatureFlagManager, new java.lang.ref.WeakReference<>(null));
    } catch (Exception e) {
      fail("Failed to set delegate to null via reflection: " + e.getMessage());
    }

    // This should trigger performTrackingDelegateCall with a null delegate
    mMockDelegate.resetTrackCalls();
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", "fb_val");
    mFeatureFlagManager.getVariantSync("track_null_delegate_flag", fallback);

    flushAllLoopers();

    // Tracking should NOT have been called because delegate is null
    assertEquals("Track should not be called when delegate is null", 0, mMockDelegate.trackCalls.size());
  }

  // ---- Coverage Tests for handler message paths ----

  @Test
  public void testFetchCompleteHandlerPath_successParsesFlags() throws InterruptedException {
    // Tests the MSG_COMPLETE_FETCH handler path with a successful response
    setupFlagsConfig(true, new JSONObject());

    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("handler_flag_1", new MixpanelFlagVariant("hv1", "handler_value_1"));
    serverFlags.put("handler_flag_2", new MixpanelFlagVariant("hv2", 42));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue("Flags should be ready after fetch complete", mFeatureFlagManager.areFlagsReady());

    // Verify flags were correctly parsed through the handler
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", "fb_val");
    MixpanelFlagVariant result1 = mFeatureFlagManager.getVariantSync("handler_flag_1", fallback);
    assertEquals("hv1", result1.key);
    assertEquals("handler_value_1", result1.value);

    MixpanelFlagVariant result2 = mFeatureFlagManager.getVariantSync("handler_flag_2", fallback);
    assertEquals("hv2", result2.key);
    assertEquals(42, result2.value);
  }

  @Test
  public void testFetchIfNeededTriggeredByGetVariant() throws InterruptedException {
    // Tests that MSG_FETCH_IF_NEEDED is triggered when getVariant is called without flags loaded
    setupFlagsConfig(true, new JSONObject());
    assertFalse("Flags should not be ready initially", mFeatureFlagManager.areFlagsReady());

    // Prepare a response for the fetch that will be triggered
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("auto_fetch_flag", new MixpanelFlagVariant("auto_v", "auto_value"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Call getVariant which should trigger MSG_FETCH_IF_NEEDED internally
    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<MixpanelFlagVariant> resultRef = new AtomicReference<>();
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", "fb_val");

    mFeatureFlagManager.getVariant(
        "auto_fetch_flag",
        fallback,
        result -> {
          resultRef.set(result);
          latch.countDown();
        });

    flushAllLoopers();
    assertTrue("Callback should complete", latch.await(ASYNC_TEST_TIMEOUT_MS * 2, TimeUnit.MILLISECONDS));

    assertNotNull(resultRef.get());
    assertEquals("auto_v", resultRef.get().key);
    assertEquals("auto_value", resultRef.get().value);
    assertTrue("Flags should be ready after auto-fetch", mFeatureFlagManager.areFlagsReady());
  }

  // ---- Coverage Test for fetch with RuntimeException ----

  @Test
  public void testFetchWithRuntimeException() throws InterruptedException {
    // Tests the generic Exception catch path in performFetchRequest
    setupFlagsConfig(true, new JSONObject());

    mMockRemoteService.addError(new RuntimeException("Unexpected runtime error"));

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    CapturedRequest request = mMockRemoteService.takeRequest(ASYNC_TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    assertNotNull("A network request should have been made", request);
    assertFalse("Flags should not be ready after RuntimeException", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testFetchWithNullDelegate() throws InterruptedException {
    // Tests the null delegate early-return path in performFetchRequest
    setupFlagsConfig(true, new JSONObject());

    // Clear the delegate via reflection before triggering fetch
    try {
      Field delegateField = FeatureFlagManager.class.getDeclaredField("mDelegate");
      delegateField.setAccessible(true);
      delegateField.set(mFeatureFlagManager, new java.lang.ref.WeakReference<>(null));
    } catch (Exception e) {
      fail("Failed to set delegate to null: " + e.getMessage());
    }

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    // No network request should be made since delegate is null
    CapturedRequest request = mMockRemoteService.takeRequest(500, TimeUnit.MILLISECONDS);
    assertNull("No network request should be made when delegate is null", request);
    assertFalse("Flags should not be ready when delegate is null", mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testSuccessfulFetchSetsTimingProperties() throws InterruptedException, JSONException {
    // Verifies that after a successful fetch, timing is set (covers the fetchTiming code path)
    setupFlagsConfig(true, new JSONObject());

    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("timing_flag", new MixpanelFlagVariant("tv", "timing_value"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue("Flags should be ready", mFeatureFlagManager.areFlagsReady());

    // Access the fetch timing via reflection
    try {
      Field fetchTimingField = FeatureFlagManager.class.getDeclaredField("mFetchTiming");
      fetchTimingField.setAccessible(true);
      Object fetchTiming = fetchTimingField.get(mFeatureFlagManager);
      assertNotNull("FetchTiming should be set after successful fetch", fetchTiming);

      // Verify timing values are reasonable
      Field timeLastFetchedField = fetchTiming.getClass().getDeclaredField("timeLastFetched");
      timeLastFetchedField.setAccessible(true);
      long timeLastFetched = (long) timeLastFetchedField.get(fetchTiming);
      assertTrue("timeLastFetched should be positive", timeLastFetched > 0);

      Field fetchLatencyField = fetchTiming.getClass().getDeclaredField("fetchLatencyMs");
      fetchLatencyField.setAccessible(true);
      long fetchLatencyMs = (long) fetchLatencyField.get(fetchTiming);
      assertTrue("fetchLatencyMs should be non-negative", fetchLatencyMs >= 0);
    } catch (Exception e) {
      fail("Failed to access FetchTiming via reflection: " + e.getMessage());
    }
  }

  @Test
  public void testFailedFetchStillSetsTimingProperties() throws InterruptedException {
    // Verifies that even after a failed fetch, timing is updated (covers the
    // timing code after the try-catch block in performFetchRequest)
    setupFlagsConfig(true, new JSONObject());

    mMockRemoteService.addError(new IOException("Network error for timing test"));

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();

    assertFalse("Flags should not be ready after failed fetch", mFeatureFlagManager.areFlagsReady());

    // Even on failure, the timing should be updated
    try {
      Field fetchTimingField = FeatureFlagManager.class.getDeclaredField("mFetchTiming");
      fetchTimingField.setAccessible(true);
      Object fetchTiming = fetchTimingField.get(mFeatureFlagManager);
      assertNotNull("FetchTiming should be set even after failed fetch", fetchTiming);

      Field timeLastFetchedField = fetchTiming.getClass().getDeclaredField("timeLastFetched");
      timeLastFetchedField.setAccessible(true);
      long timeLastFetched = (long) timeLastFetchedField.get(fetchTiming);
      assertTrue("timeLastFetched should be positive even after failure", timeLastFetched > 0);
    } catch (Exception e) {
      fail("Failed to access FetchTiming via reflection: " + e.getMessage());
    }
  }

  @Test
  public void testMultipleErrorResponseTypes_flagsRecoverOnRetry() throws InterruptedException {
    // Tests that after various error responses, a successful retry works
    setupFlagsConfig(true, new JSONObject());

    // First attempt: error response
    JSONObject errorResponse = new JSONObject();
    try {
      errorResponse.put("error", "rate limited");
    } catch (JSONException e) {
      fail("Failed to create test JSON");
    }
    mMockRemoteService.addResponse(errorResponse);

    mFeatureFlagManager.loadFlags();
    flushAllLoopers();
    assertFalse("Flags should not be ready after error response", mFeatureFlagManager.areFlagsReady());

    // Second attempt: successful response
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("retry_flag", new MixpanelFlagVariant("rv", "retry_value"));
    mMockRemoteService.addResponse(
        createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));

    // Create a new manager to simulate retry (since the old one already fetched)
    mFeatureFlagManager = new FeatureFlagManager(mMockDelegate, mMockRemoteService,
        new FlagsConfig(true, new JSONObject(), VariantLookupPolicy.networkOnly()));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();

    assertTrue("Flags should be ready after successful retry", mFeatureFlagManager.areFlagsReady());

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", "fb_val");
    MixpanelFlagVariant result = mFeatureFlagManager.getVariantSync("retry_flag", fallback);
    assertEquals("rv", result.key);
    assertEquals("retry_value", result.value);
  }

  // ---- Hardening against hostile /flags/ responses ----

  private static String deeplyNestedFlagsResponse(int depth) {
    StringBuilder builder = new StringBuilder("{\"flags\":{\"deep_flag\":{\"variant_key\":\"k\",\"variant_value\":");
    for (int i = 0; i < depth; i++) {
      builder.append('[');
    }
    for (int i = 0; i < depth; i++) {
      builder.append(']');
    }
    return builder.append("}}}").toString();
  }

  private static JSONObject pendingEvent(String flagKey, String eventName, @Nullable JSONObject filters)
      throws JSONException {
    JSONObject event = new JSONObject();
    event.put("flag_key", flagKey);
    event.put("flag_id", "id_" + flagKey);
    event.put("project_id", 1L);
    event.put("first_time_event_hash", "hash_" + flagKey);
    event.put("event_name", eventName);
    if (filters != null) {
      event.put("property_filters", filters);
    }
    event.put("pending_variant", new JSONObject().put("variant_key", "activated").put("variant_value", true));
    return event;
  }

  private void loadFlagsAndWaitForCompletion(boolean[] outcome) throws InterruptedException {
    final CountDownLatch done = new CountDownLatch(1);
    mFeatureFlagManager.loadFlags(
        success -> {
          outcome[0] = success;
          done.countDown();
        });
    for (int i = 0; i < 40 && done.getCount() > 0; i++) {
      flushAllLoopers();
    }
    assertEquals("Fetch completion callback should have run", 0, done.getCount());
  }

  @Test
  public void testLoadFlags_veryDeeplyNestedResponse_failsFetchWithoutCrashing()
      throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    mMockRemoteService.addResponse(deeplyNestedFlagsResponse(10_000).getBytes(StandardCharsets.UTF_8));

    boolean[] outcome = {true};
    loadFlagsAndWaitForCompletion(outcome);

    assertFalse("A too-deeply-nested response should fail the fetch", outcome[0]);
    assertFalse(mFeatureFlagManager.areFlagsReady());
  }

  @Test
  public void testLoadFlags_afterDeeplyNestedResponse_nextFetchStillWorks() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    mMockRemoteService.addResponse(deeplyNestedFlagsResponse(10_000).getBytes(StandardCharsets.UTF_8));
    boolean[] firstOutcome = {true};
    loadFlagsAndWaitForCompletion(firstOutcome);
    assertFalse(firstOutcome[0]);

    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("normal_flag", new MixpanelFlagVariant("v1", "value"));
    mMockRemoteService.addResponse(createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    boolean[] secondOutcome = {false};
    loadFlagsAndWaitForCompletion(secondOutcome);

    assertTrue("Fetching must not stay stuck after a rejected response", secondOutcome[0]);
    assertEquals("v1", mFeatureFlagManager.getVariantSync("normal_flag", new MixpanelFlagVariant("fb", "fb")).key);
  }

  @Test
  public void testLoadFlags_nestedValueWithinLimit_isParsed() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    mMockRemoteService.addResponse(deeplyNestedFlagsResponse(20).getBytes(StandardCharsets.UTF_8));

    boolean[] outcome = {false};
    loadFlagsAndWaitForCompletion(outcome);

    assertTrue(outcome[0]);
    assertEquals("k", mFeatureFlagManager.getVariantSync("deep_flag", new MixpanelFlagVariant("fb", "fb")).key);
  }

  @Test
  public void testLoadFlags_responseWithLeadingByteOrderMark_isParsed() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    mMockRemoteService.addResponse(
        ("\uFEFF" + deeplyNestedFlagsResponse(2)).getBytes(StandardCharsets.UTF_8));

    boolean[] outcome = {false};
    loadFlagsAndWaitForCompletion(outcome);

    assertTrue(outcome[0]);
  }

  @Test
  public void testLoadFlags_errorThrownByHttpLayer_resetsFetchingState() throws InterruptedException {
    setupFlagsConfig(true, new JSONObject());
    mMockRemoteService.addThrowable(new StackOverflowError("simulated"));
    boolean[] firstOutcome = {true};
    loadFlagsAndWaitForCompletion(firstOutcome);
    assertFalse("An Error during the fetch should fail it, not escape", firstOutcome[0]);

    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("after_error", new MixpanelFlagVariant("v", "x"));
    mMockRemoteService.addResponse(createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    boolean[] secondOutcome = {false};
    loadFlagsAndWaitForCompletion(secondOutcome);
    assertTrue("mIsFetching must have been reset by the failed fetch", secondOutcome[0]);
  }

  @Test
  public void testCompleteFetch_errorWhileParsing_resetsFetchingState() throws Exception {
    final JSONObject explodingResponse = Mockito.mock(JSONObject.class);
    Mockito.when(explodingResponse.has(Mockito.anyString())).thenThrow(new StackOverflowError("simulated"));
    Field isFetchingField = FeatureFlagManager.class.getDeclaredField("mIsFetching");
    isFetchingField.setAccessible(true);
    isFetchingField.setBoolean(mFeatureFlagManager, true);

    mFeatureFlagManager.completeFetch(true, explodingResponse);

    assertFalse("mIsFetching must be reset when parsing throws an Error", isFetchingField.getBoolean(mFeatureFlagManager));
    assertFalse(mFeatureFlagManager.areFlagsReady());
  }

  private FeatureFlagManager newPersistingManager(SharedPreferences prefs) {
    return new FeatureFlagManager(
        mMockDelegate,
        mMockRemoteService,
        new FlagsConfig(true, new JSONObject(), VariantLookupPolicy.persistenceUntilNetworkSuccess()),
        CompletableFuture.completedFuture(prefs));
  }

  private JSONArray persistedPendingEvents(SharedPreferences prefs) throws JSONException {
    String blob = prefs.getString("mixpanel.flags.persistence", null);
    assertNotNull("A response should have been persisted", blob);
    return new JSONObject(blob).getJSONObject("response").getJSONArray("pending_first_time_events");
  }

  @Test
  public void testPendingFirstTimeEvents_rejectedRulesAreNeitherEvaluatedNorPersisted() throws Exception {
    final SharedPreferences prefs =
        mContext.getSharedPreferences("sdk_h4_rejected_rules", Context.MODE_PRIVATE);
    prefs.edit().clear().commit();
    mFeatureFlagManager.shutdown();
    mFeatureFlagManager = newPersistingManager(prefs);

    JSONArray largeList = new JSONArray();
    for (int i = 0; i < FirstTimeEventChecker.MAX_FILTER_NODES + 1; i++) {
      largeList.put("s" + i);
    }
    JSONArray pending = new JSONArray()
        .put(pendingEvent("flag_ok", "EvtOk", new JSONObject("{\"===\":[{\"var\":\"p\"},\"v\"]}")))
        .put(pendingEvent("flag_cat", "EvtCat",
            new JSONObject("{\"===\":[{\"cat\":[\"a\",\"b\"]},\"ab\"]}")))
        .put(pendingEvent("flag_big", "EvtBig",
            new JSONObject().put("in", new JSONArray().put(new JSONObject().put("var", "p")).put(largeList))));
    JSONObject response = new JSONObject().put("flags", new JSONObject()).put("pending_first_time_events", pending);
    mMockRemoteService.addResponse(response);

    boolean[] outcome = {false};
    loadFlagsAndWaitForCompletion(outcome);
    assertTrue(outcome[0]);

    JSONArray persisted = persistedPendingEvents(prefs);
    assertEquals("Only the acceptable rule is persisted", 1, persisted.length());
    assertEquals("flag_ok", persisted.getJSONObject(0).getString("flag_key"));

    mFeatureFlagManager.checkFirstTimeEvent("EvtCat", new JSONObject().put("p", "s0"));
    mFeatureFlagManager.checkFirstTimeEvent("EvtBig", new JSONObject().put("p", "s0"));
    mFeatureFlagManager.checkFirstTimeEvent("EvtOk", new JSONObject().put("p", "v"));
    flushAllLoopers();

    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", "fb");
    assertEquals("activated", mFeatureFlagManager.getVariantSync("flag_ok", fallback).key);
    assertEquals("fb", mFeatureFlagManager.getVariantSync("flag_cat", fallback).key);
    assertEquals("fb", mFeatureFlagManager.getVariantSync("flag_big", fallback).key);
  }

  @Test
  public void testPendingFirstTimeEvents_countIsCapped() throws Exception {
    final SharedPreferences prefs =
        mContext.getSharedPreferences("sdk_h4_event_cap", Context.MODE_PRIVATE);
    prefs.edit().clear().commit();
    mFeatureFlagManager.shutdown();
    mFeatureFlagManager = newPersistingManager(prefs);

    JSONArray pending = new JSONArray();
    for (int i = 0; i < FeatureFlagManager.MAX_PENDING_FIRST_TIME_EVENTS + 50; i++) {
      pending.put(pendingEvent("flag_" + i, "Evt" + i, null));
    }
    mMockRemoteService.addResponse(
        new JSONObject().put("flags", new JSONObject()).put("pending_first_time_events", pending));

    boolean[] outcome = {false};
    loadFlagsAndWaitForCompletion(outcome);
    assertTrue(outcome[0]);

    assertEquals(
        FeatureFlagManager.MAX_PENDING_FIRST_TIME_EVENTS, persistedPendingEvents(prefs).length());
    mFeatureFlagManager.checkFirstTimeEvent("Evt0", new JSONObject());
    mFeatureFlagManager.checkFirstTimeEvent(
        "Evt" + (FeatureFlagManager.MAX_PENDING_FIRST_TIME_EVENTS + 1), new JSONObject());
    flushAllLoopers();
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", "fb");
    assertEquals("activated", mFeatureFlagManager.getVariantSync("flag_0", fallback).key);
    assertEquals(
        "fb",
        mFeatureFlagManager
            .getVariantSync("flag_" + (FeatureFlagManager.MAX_PENDING_FIRST_TIME_EVENTS + 1), fallback)
            .key);
  }

  @Test
  public void testPendingFirstTimeEvents_invalidAndDuplicateEntriesDoNotUseUpTheCap() throws Exception {
    final SharedPreferences prefs =
        mContext.getSharedPreferences("sdk_h4_event_cap_junk", Context.MODE_PRIVATE);
    prefs.edit().clear().commit();
    mFeatureFlagManager.shutdown();
    mFeatureFlagManager = newPersistingManager(prefs);

    JSONArray pending = new JSONArray();
    for (int i = 0; i < FeatureFlagManager.MAX_PENDING_FIRST_TIME_EVENTS; i++) {
      pending.put(new JSONObject());
      pending.put(pendingEvent("flag_dup", "EvtDup", null));
    }
    pending.put(pendingEvent("flag_last", "EvtLast", null));
    mMockRemoteService.addResponse(
        new JSONObject().put("flags", new JSONObject()).put("pending_first_time_events", pending));

    boolean[] outcome = {false};
    loadFlagsAndWaitForCompletion(outcome);
    assertTrue(outcome[0]);

    assertEquals(2, persistedPendingEvents(prefs).length());
    mFeatureFlagManager.checkFirstTimeEvent("EvtDup", new JSONObject());
    mFeatureFlagManager.checkFirstTimeEvent("EvtLast", new JSONObject());
    flushAllLoopers();
    MixpanelFlagVariant fallback = new MixpanelFlagVariant("fb", "fb");
    assertEquals("activated", mFeatureFlagManager.getVariantSync("flag_dup", fallback).key);
    assertEquals("activated", mFeatureFlagManager.getVariantSync("flag_last", fallback).key);
  }

  @Test
  public void testPersistedBlobThatIsTooDeeplyNested_isClearedAndNotLoaded() throws Exception {
    final SharedPreferences prefs =
        mContext.getSharedPreferences("sdk_h4_deep_blob", Context.MODE_PRIVATE);
    StringBuilder blob = new StringBuilder("{\"persistedAt\":")
        .append(System.currentTimeMillis())
        .append(",\"distinctId\":\"")
        .append(TEST_DISTINCT_ID)
        .append("\",\"response\":");
    blob.append(deeplyNestedFlagsResponse(10_000)).append('}');
    prefs.edit().putString("mixpanel.flags.persistence", blob.toString()).commit();

    mFeatureFlagManager.shutdown();
    mFeatureFlagManager = newPersistingManager(prefs);
    flushAllLoopers();

    assertFalse(mFeatureFlagManager.areFlagsReady());
    assertNull("The hostile blob should be removed", prefs.getString("mixpanel.flags.persistence", null));
  }

  @Test
  public void testGetVariantSync_whenWorkerThreadIsBusy_abandonsLookupAndLaterCallStillTracks() throws Exception {
    setupFlagsConfig(true, new JSONObject());
    Map<String, MixpanelFlagVariant> serverFlags = new HashMap<>();
    serverFlags.put("busy_flag", new MixpanelFlagVariant("v", "x"));
    mMockRemoteService.addResponse(createFlagsResponseJson(serverFlags).getBytes(StandardCharsets.UTF_8));
    mFeatureFlagManager.loadFlags();
    waitForFlagsReady();
    assertTrue(mFeatureFlagManager.areFlagsReady());

    Field handlerField = FeatureFlagManager.class.getDeclaredField("mHandler");
    handlerField.setAccessible(true);
    final android.os.Handler workerHandler = (android.os.Handler) handlerField.get(mFeatureFlagManager);
    final CountDownLatch releaseWorker = new CountDownLatch(1);
    mMockDelegate.trackCalledLatch = new CountDownLatch(1);
    workerHandler.post(
        () -> {
          try {
            releaseWorker.await();
          } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
          }
        });

    try {
      long startNanos = System.nanoTime();
      MixpanelFlagVariant result =
          mFeatureFlagManager.getVariantSync("busy_flag", new MixpanelFlagVariant("fb", "fb"));
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertEquals("fb", result.key);
      assertTrue("Should wait about the timeout, waited " + elapsedMs, elapsedMs >= FeatureFlagManager.SYNC_CALL_TIMEOUT_MS - 100);
      assertTrue("Should not wait far past the timeout, waited " + elapsedMs, elapsedMs < FeatureFlagManager.SYNC_CALL_TIMEOUT_MS + 3000);
    } finally {
      releaseWorker.countDown();
    }

    // The abandoned lookup must not have run, so the exposure event is still owed to the next call.
    flushAllLoopers();
    assertEquals("Abandoned lookup must not track", 0, mMockDelegate.trackCalls.size());

    MixpanelFlagVariant secondResult =
        mFeatureFlagManager.getVariantSync("busy_flag", new MixpanelFlagVariant("fb", "fb"));
    flushAllLoopers();

    assertEquals("v", secondResult.key);
    assertTrue(
        "Exposure should be tracked on the call that returns the variant",
        mMockDelegate.trackCalledLatch.await(2, TimeUnit.SECONDS));
    assertEquals(1, mMockDelegate.trackCalls.size());
    assertEquals("busy_flag", mMockDelegate.trackCalls.get(0).properties.getString("Experiment name"));
  }
}
