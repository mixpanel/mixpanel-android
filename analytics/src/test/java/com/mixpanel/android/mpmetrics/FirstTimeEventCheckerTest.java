package com.mixpanel.android.mpmetrics;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class FirstTimeEventCheckerTest {

  private static JSONObject rule(String json) throws JSONException {
    return new JSONObject(json);
  }

  @Test
  public void testAcceptsOperatorsTheServerEmits() throws JSONException {
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(null));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(new JSONObject()));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"===\":[{\"var\":\"category\"},\"electronics\"]}")));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"==\":[{\"var\":\"category\"},\"electronics\"]}")));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"and\":[{\"!==\":[{\"var\":\"a\"},1]},{\"or\":[{\">\":[{\"var\":\"b\"},2]},"
            + "{\"in\":[{\"var\":\"c\"},[\"x\",\"y\"]]}]}]}")));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"semver_compare\":[{\"var\":\"version\"},\">=\",\"1.2.3\"]}")));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"datetime_compare\":[{\"var\":\"when\"},\"<\",1700000000000]}")));
  }

  @Test
  public void testAcceptsListQuantifierOperators() throws JSONException {
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"some\":[{\"var\":\"tags\"},{\"===\":[{\"var\":\"\"},\"vip\"]}]}")));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"all\":[{\"var\":\"tags\"},{\"in\":[{\"var\":\"\"},[\"a\",\"b\"]]}]}")));
  }

  @Test
  public void testAcceptsLargeInListWithinNodeLimit() throws JSONException {
    JSONArray values = new JSONArray();
    for (int i = 0; i < 500; i++) {
      values.put("value" + i);
    }
    JSONObject rule =
        new JSONObject().put("in", new JSONArray().put(new JSONObject().put("var", "x")).put(values));
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(rule));
  }

  @Test
  public void testSomeAndAllEvaluateAgainstEventProperties() throws JSONException {
    JSONObject vipProps = new JSONObject().put("tags", new JSONArray().put("new").put("vip"));
    JSONObject otherProps = new JSONObject().put("tags", new JSONArray().put("new"));
    JSONObject some = rule("{\"some\":[{\"var\":\"tags\"},{\"===\":[{\"var\":\"\"},\"vip\"]}]}");
    JSONObject all = rule("{\"all\":[{\"var\":\"tags\"},{\"===\":[{\"var\":\"\"},\"vip\"]}]}");

    assertTrue(FirstTimeEventChecker.propertyFiltersMatch(vipProps, some));
    assertFalse(FirstTimeEventChecker.propertyFiltersMatch(otherProps, some));
    assertFalse(FirstTimeEventChecker.propertyFiltersMatch(vipProps, all));
    assertTrue(FirstTimeEventChecker.propertyFiltersMatch(
        new JSONObject().put("tags", new JSONArray().put("vip")), all));
  }

  @Test
  public void testRejectsOperatorsOutsideTheWhitelist() throws JSONException {
    String[] rules = {
      "{\"map\":[[1,2,3],{\"+\":[{\"var\":\"\"},1]}]}",
      "{\"reduce\":[[1,2,3],{\"+\":[{\"var\":\"current\"},{\"var\":\"accumulator\"}]},0]}",
      "{\"cat\":[\"a\",\"b\"]}",
      "{\"merge\":[[1],[2]]}",
      "{\"filter\":[[1,2],{\">\":[{\"var\":\"\"},1]}]}",
      "{\"+\":[1,2]}",
    };
    for (String json : rules) {
      assertFalse(json, FirstTimeEventChecker.isFilterAcceptable(rule(json)));
    }
  }

  @Test
  public void testRejectsNonWhitelistedOperatorNestedInsideAllowedOnes() throws JSONException {
    assertFalse(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"and\":[{\"===\":[{\"cat\":[\"a\",\"b\"]},\"ab\"]}]}")));
  }

  @Test
  public void testRejectsListQuantifierNestedInsideAnother() throws JSONException {
    assertFalse(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"all\":[{\"var\":\"a\"},{\"some\":[{\"var\":\"b\"},{\"===\":[{\"var\":\"\"},1]}]}]}")));
    assertFalse(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"all\":[[1,2],{\"and\":[{\"all\":[[1,2],{\"===\":[1,1]}]}]}]}")));
  }

  @Test
  public void testAcceptsSiblingListQuantifiers() throws JSONException {
    assertTrue(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"and\":[{\"some\":[{\"var\":\"a\"},{\"===\":[{\"var\":\"\"},1]}]},"
            + "{\"all\":[{\"var\":\"b\"},{\"===\":[{\"var\":\"\"},2]}]}]}")));
  }

  @Test
  public void testRejectsObjectsWithMoreThanOneKey() throws JSONException {
    assertFalse(FirstTimeEventChecker.isFilterAcceptable(
        rule("{\"===\":[1,1],\"cat\":[\"a\"]}")));
  }

  @Test
  public void testRejectsTooDeepRule() throws JSONException {
    JSONObject innermost = rule("{\"===\":[1,1]}");
    JSONObject current = innermost;
    for (int i = 0; i < FirstTimeEventChecker.MAX_FILTER_DEPTH; i++) {
      current = new JSONObject().put("and", new JSONArray().put(current));
    }
    assertFalse(FirstTimeEventChecker.isFilterAcceptable(current));
  }

  @Test
  public void testRejectsOversizedRule() throws JSONException {
    JSONArray values = new JSONArray();
    for (int i = 0; i < FirstTimeEventChecker.MAX_FILTER_NODES + 1; i++) {
      values.put("value" + i);
    }
    JSONObject oversized =
        new JSONObject().put("in", new JSONArray().put(new JSONObject().put("var", "x")).put(values));
    assertFalse(FirstTimeEventChecker.isFilterAcceptable(oversized));
  }

  @Test
  public void testPropertyFiltersMatchEvaluatesAcceptedRule() throws JSONException {
    JSONObject props = new JSONObject().put("category", "electronics");
    assertTrue(FirstTimeEventChecker.propertyFiltersMatch(
        props, rule("{\"===\":[{\"var\":\"category\"},\"electronics\"]}")));
    assertFalse(FirstTimeEventChecker.propertyFiltersMatch(
        props, rule("{\"===\":[{\"var\":\"category\"},\"books\"]}")));
  }

  @Test
  public void testPropertyFiltersMatchTreatsRejectedRuleAsNonMatch() throws JSONException {
    JSONObject props = new JSONObject().put("category", "ab");
    assertFalse(FirstTimeEventChecker.propertyFiltersMatch(
        props, rule("{\"===\":[{\"cat\":[\"a\",\"b\"]},{\"var\":\"category\"}]}")));
  }

  @Test
  public void testPropertyFiltersMatchSurvivesDeeplyNestedEventProperties() throws JSONException {
    JSONObject deepProperty = new JSONObject();
    for (int i = 0; i < 20_000; i++) {
      deepProperty = new JSONObject().put("k", deepProperty);
    }
    JSONObject props = new JSONObject().put("nested", deepProperty);
    assertFalse(FirstTimeEventChecker.propertyFiltersMatch(
        props, rule("{\"===\":[{\"var\":\"x\"},1]}")));
  }
}
