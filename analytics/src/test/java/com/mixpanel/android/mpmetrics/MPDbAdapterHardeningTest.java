package com.mixpanel.android.mpmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class MPDbAdapterHardeningTest {
  private static final String TOKEN = "HARDENING TOKEN";

  private Context mContext;
  private String mDbName;
  private MPDbAdapter mAdapter;

  @Before
  public void setUp() {
    mContext = ApplicationProvider.getApplicationContext();
    mDbName = "MPDbAdapterHardening-" + UUID.randomUUID();
    mAdapter = new MPDbAdapter(mContext, mDbName, MPConfig.getInstance(mContext, null));
    // Opening the database creates the file that the raw-SQL helpers below open directly
    mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, "WARM UP");
  }

  @After
  public void tearDown() {
    mAdapter.deleteDB();
  }

  @Test
  public void recordOverTheLimitIsRejectedAtInsert() throws JSONException {
    final JSONObject oversized = recordOfExactBytes(MPDbAdapter.MAX_RECORD_BYTES + 1);

    assertEquals(MPDbAdapter.DB_UPDATE_ERROR, mAdapter.addJSON(oversized, TOKEN, MPDbAdapter.Table.EVENTS));

    assertNull(mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN));
  }

  @Test
  public void recordLimitIsMeasuredInUtf8BytesNotCharacters() throws JSONException {
    // Fewer characters than the limit, but three bytes each in UTF-8
    final int characters = MPDbAdapter.MAX_RECORD_BYTES / 3 + 1000;
    final StringBuilder value = new StringBuilder();
    for (int i = 0; i < characters; i++) {
      value.append('\u20ac');
    }
    final JSONObject record = new JSONObject().put("value", value.toString());
    assertTrue(record.toString().length() < MPDbAdapter.MAX_RECORD_BYTES);
    assertTrue(record.toString().getBytes(StandardCharsets.UTF_8).length > MPDbAdapter.MAX_RECORD_BYTES);

    assertEquals(MPDbAdapter.DB_UPDATE_ERROR, mAdapter.addJSON(record, TOKEN, MPDbAdapter.Table.PEOPLE));
  }

  @Test
  public void recordExactlyAtTheLimitIsStoredAndSentAlone() throws JSONException {
    final JSONObject atLimit = recordOfExactBytes(MPDbAdapter.MAX_RECORD_BYTES);
    assertEquals(1, mAdapter.addJSON(atLimit, TOKEN, MPDbAdapter.Table.EVENTS));

    final String[] batch = mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN);

    assertNotNull(batch);
    assertEquals(1, new JSONArray(batch[1]).length());
  }

  @Test
  public void oversizedRecordDoesNotDisturbQueuedRecords() throws JSONException {
    mAdapter.addJSON(new JSONObject().put("event", "before"), TOKEN, MPDbAdapter.Table.EVENTS);
    mAdapter.addJSON(
        recordOfExactBytes(MPDbAdapter.MAX_RECORD_BYTES + 1), TOKEN, MPDbAdapter.Table.EVENTS);
    mAdapter.addJSON(new JSONObject().put("event", "after"), TOKEN, MPDbAdapter.Table.EVENTS);

    final String[] batch = mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN);

    assertEquals(2, new JSONArray(batch[1]).length());
    assertEquals("2", batch[2]);
  }

  @Test
  public void batchStaysWithinTheByteBudget() throws JSONException {
    final int recordBytes = MPDbAdapter.MAX_BATCH_BYTES / 3 - 1000;
    final int recordCount = 7;
    for (int i = 0; i < recordCount; i++) {
      mAdapter.addJSON(recordOfExactBytes(recordBytes).put("n", i), TOKEN, MPDbAdapter.Table.EVENTS);
    }

    int seenRecords = 0;
    int batches = 0;
    String[] batch;
    while ((batch = mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN)) != null) {
      assertTrue(
          "batch of " + batch[1].length() + " bytes is over budget",
          batch[1].getBytes(StandardCharsets.UTF_8).length <= MPDbAdapter.MAX_BATCH_BYTES);
      final JSONArray records = new JSONArray(batch[1]);
      assertEquals("records keep their queue order", seenRecords, records.getJSONObject(0).getInt("n"));
      seenRecords += records.length();
      batches++;
      mAdapter.cleanupEvents(batch[0], MPDbAdapter.Table.EVENTS, TOKEN);
    }

    assertEquals(recordCount, seenRecords);
    assertTrue("a full queue needs several batches", batches > 1);
  }

  @Test
  public void batchByteBudgetCountsTheArrayBracketsAndCommas() throws JSONException {
    final int recordBytes = MPDbAdapter.MAX_BATCH_BYTES / 2;
    mAdapter.addJSON(recordOfExactBytes(recordBytes), TOKEN, MPDbAdapter.Table.EVENTS);
    mAdapter.addJSON(recordOfExactBytes(recordBytes), TOKEN, MPDbAdapter.Table.EVENTS);

    final String[] batch = mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN);

    assertTrue(
        "batch of " + batch[1].length() + " bytes is over budget",
        batch[1].getBytes(StandardCharsets.UTF_8).length <= MPDbAdapter.MAX_BATCH_BYTES);
  }

  @Test
  public void rowLeftOutOfAByteLimitedBatchIsKeptWhenTheClockMovedBack() throws JSONException {
    final int recordBytes = MPDbAdapter.MAX_BATCH_BYTES / 2 + 100_000;
    final long now = System.currentTimeMillis();
    insertRawRow(MPDbAdapter.Table.EVENTS, recordOfExactBytes(recordBytes).put("n", 0).toString(), now);
    // the clock moved back before the second insert
    insertRawRow(MPDbAdapter.Table.EVENTS, recordOfExactBytes(recordBytes).put("n", 1).toString(), now - 60_000);

    assertEquals(2, drainQueue(MPDbAdapter.Table.EVENTS));
  }

  @Test
  public void rowLeftOutOfACountLimitedBatchIsKeptWhenTheClockMovedBack() throws JSONException {
    final int batchSize = MPConfig.getInstance(mContext, null).getFlushBatchSize();
    final long now = System.currentTimeMillis();
    insertRawRow(MPDbAdapter.Table.EVENTS, new JSONObject().put("n", 0).toString(), now);
    // the clock moved back, then a full batch of rows was queued
    for (int i = 1; i <= batchSize; i++) {
      insertRawRow(MPDbAdapter.Table.EVENTS, new JSONObject().put("n", i).toString(), now - 60_000);
    }

    assertEquals(batchSize + 1, drainQueue(MPDbAdapter.Table.EVENTS));
  }

  @Test
  public void batchAlwaysIncludesAtLeastOneRecord() throws JSONException {
    mAdapter.addJSON(recordOfExactBytes(MPDbAdapter.MAX_RECORD_BYTES), TOKEN, MPDbAdapter.Table.EVENTS);
    mAdapter.addJSON(recordOfExactBytes(MPDbAdapter.MAX_RECORD_BYTES), TOKEN, MPDbAdapter.Table.EVENTS);

    final String[] batch = mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN);

    assertEquals(1, new JSONArray(batch[1]).length());
    assertEquals("2", batch[2]);
  }

  @Test
  public void unreadableRowsAreDeletedAndTheRestOfTheQueueStillSends() throws JSONException {
    mAdapter.addJSON(new JSONObject().put("event", "first"), TOKEN, MPDbAdapter.Table.EVENTS);
    insertRawRow(MPDbAdapter.Table.EVENTS, "this is not json");
    insertRawRow(MPDbAdapter.Table.EVENTS, hugeLegacyRow());
    mAdapter.addJSON(new JSONObject().put("event", "last"), TOKEN, MPDbAdapter.Table.EVENTS);

    final String[] batch = mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN);

    final JSONArray records = new JSONArray(batch[1]);
    assertEquals(2, records.length());
    assertEquals("first", records.getJSONObject(0).getString("event"));
    assertEquals("last", records.getJSONObject(1).getString("event"));
    assertEquals("2", batch[2]);
    assertEquals(2, rowCount(MPDbAdapter.Table.EVENTS));
  }

  @Test
  public void queueMadeOnlyOfUnreadableRowsIsEmptiedInsteadOfRetriedForever() {
    insertRawRow(MPDbAdapter.Table.EVENTS, "this is not json");
    insertRawRow(MPDbAdapter.Table.EVENTS, hugeLegacyRow());

    assertNull(mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN));

    assertEquals(0, rowCount(MPDbAdapter.Table.EVENTS));
  }

  @Test
  public void unreadableRowsOfOtherTokensAreLeftAlone() {
    final String otherToken = "OTHER TOKEN";
    insertRawRow(MPDbAdapter.Table.EVENTS, otherToken, "this is not json");

    assertNull(mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN));

    assertEquals(1, rowCount(MPDbAdapter.Table.EVENTS));
  }

  @Test
  public void oversizedAnonymousUpdateIsDroppedAndTheRestMoveToPeople() throws JSONException {
    mAdapter.addJSON(new JSONObject().put("$set", new JSONObject().put("a", 1)), TOKEN, MPDbAdapter.Table.ANONYMOUS_PEOPLE);
    insertRawRow(MPDbAdapter.Table.ANONYMOUS_PEOPLE, hugeLegacyRow());

    mAdapter.pushAnonymousUpdatesToPeopleDb(TOKEN, "user");

    final String[] batch = mAdapter.generateDataString(MPDbAdapter.Table.PEOPLE, TOKEN);
    assertEquals(1, new JSONArray(batch[1]).length());
    assertEquals(0, rowCount(MPDbAdapter.Table.ANONYMOUS_PEOPLE));
  }

  @Test
  public void failedAnonymousPushKeepsTheDatabase() throws JSONException {
    mAdapter.addJSON(new JSONObject().put("event", "queued"), TOKEN, MPDbAdapter.Table.EVENTS);
    mAdapter.addJSON(new JSONObject().put("$set", new JSONObject().put("a", 1)), TOKEN, MPDbAdapter.Table.PEOPLE);
    dropTable(MPDbAdapter.Table.ANONYMOUS_PEOPLE);

    final int result = mAdapter.pushAnonymousUpdatesToPeopleDb(TOKEN, "user");

    assertEquals(MPDbAdapter.DB_UPDATE_ERROR, result);
    assertEquals(1, new JSONArray(mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN)[1]).length());
    assertEquals(1, new JSONArray(mAdapter.generateDataString(MPDbAdapter.Table.PEOPLE, TOKEN)[1]).length());
  }

  @Test
  public void failedAnonymousPushToUserProfileKeepsTheDatabase() throws JSONException {
    mAdapter.addJSON(new JSONObject().put("event", "queued"), TOKEN, MPDbAdapter.Table.EVENTS);
    dropTable(MPDbAdapter.Table.ANONYMOUS_PEOPLE);

    final int result = mAdapter.pushAnonymousUpdatesToUserProfileDb(TOKEN, "user", "company");

    assertEquals(MPDbAdapter.DB_UPDATE_ERROR, result);
    assertNotNull(mAdapter.generateDataString(MPDbAdapter.Table.EVENTS, TOKEN));
  }

  // A record whose serialized JSON is exactly the requested number of ASCII bytes
  private static JSONObject recordOfExactBytes(int totalBytes) throws JSONException {
    final int overhead = new JSONObject().put("padding", "").toString().length();
    final StringBuilder padding = new StringBuilder();
    for (int i = 0; i < totalBytes - overhead; i++) {
      padding.append('x');
    }
    final JSONObject record = new JSONObject().put("padding", padding.toString());
    assertEquals(totalBytes, record.toString().getBytes(StandardCharsets.UTF_8).length);
    return record;
  }

  // A row stored by a version without the size limit, larger than one CursorWindow
  private static String hugeLegacyRow() {
    final StringBuilder row = new StringBuilder("{\"padding\":\"");
    for (int i = 0; i < 3 * 1024 * 1024; i++) {
      row.append('x');
    }
    return row.append("\"}").toString();
  }

  private void insertRawRow(MPDbAdapter.Table table, String data) {
    insertRawRow(table, TOKEN, data);
  }

  private void insertRawRow(MPDbAdapter.Table table, String data, long createdAt) {
    insertRawRow(table, TOKEN, data, createdAt);
  }

  private void insertRawRow(MPDbAdapter.Table table, String token, String data) {
    insertRawRow(table, token, data, System.currentTimeMillis());
  }

  private void insertRawRow(MPDbAdapter.Table table, String token, String data, long createdAt) {
    openDatabase(
        db -> {
          final ContentValues values = new ContentValues();
          values.put(MPDbAdapter.KEY_DATA, data);
          values.put(MPDbAdapter.KEY_CREATED_AT, createdAt);
          values.put(MPDbAdapter.KEY_TOKEN, token);
          db.insert(table.getName(), null, values);
        });
  }

  // Sends and cleans up batches the way a successful flush does, returning how many records went out
  private int drainQueue(MPDbAdapter.Table table) throws JSONException {
    int sent = 0;
    String[] batch;
    while ((batch = mAdapter.generateDataString(table, TOKEN)) != null) {
      sent += new JSONArray(batch[1]).length();
      mAdapter.cleanupEvents(batch[0], table, TOKEN);
    }
    return sent;
  }

  private void dropTable(MPDbAdapter.Table table) {
    openDatabase(db -> db.execSQL("DROP TABLE " + table.getName()));
  }

  private int rowCount(MPDbAdapter.Table table) {
    final int[] count = {0};
    openDatabase(
        db -> {
          try (android.database.Cursor cursor =
              db.rawQuery("SELECT COUNT(*) FROM " + table.getName(), null)) {
            cursor.moveToFirst();
            count[0] = cursor.getInt(0);
          }
        });
    return count[0];
  }

  private void openDatabase(java.util.function.Consumer<SQLiteDatabase> action) {
    final File file = mContext.getDatabasePath(mDbName);
    final SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READWRITE);
    try {
      action.accept(db);
    } finally {
      db.close();
    }
  }
}
