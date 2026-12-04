/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 *******************************************************************************/
package org.apache.ofbiz.masterplanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Comparing scenarios against a baseline (Scenario Planning): which demands and products differ, in which run, and how
 * a demand on several pegs is summed up.
 */
public class MrpScenarioComparisonTests {

    private static Map<String, Object> peg(String orderId, String late, String shorted, long unmet, long achievable,
            String constraint) {
        Map<String, Object> peg = new HashMap<>();
        peg.put("mrpEventTypeId", "SALES_ORDER_SHIP");
        peg.put("orderId", orderId);
        peg.put("shipGroupSeqId", "00001");
        peg.put("orderItemSeqId", "00001");
        peg.put("productId", "P");
        peg.put("isLate", late);
        peg.put("isShort", shorted);
        peg.put("unmetQuantity", BigDecimal.valueOf(unmet));
        peg.put("requiredByDate", new Timestamp(achievable));
        peg.put("primaryConstraint", constraint);
        return peg;
    }

    /** A peg that also names its requirement, for the per-product counts, required by day 1 of December. */
    private static Map<String, Object> peg(String orderId, String requirementId, long quantity) {
        return peg(orderId, requirementId, quantity, "2026-12-01 09:00:00");
    }

    private static Map<String, Object> peg(String orderId, String requirementId, long quantity, String requiredBy) {
        Map<String, Object> peg = peg(orderId, "N", "N", 0, Timestamp.valueOf(requiredBy).getTime(), null);
        peg.put("requirementId", requirementId);
        peg.put("requirementTypeId", "PRODUCT_REQUIREMENT");
        peg.put("requirementQuantity", BigDecimal.valueOf(quantity));
        return peg;
    }

    private static Map<String, Object> against(List<Map<String, Object>> baseline, Object... runsAndPegs) {
        Map<String, List<Map<String, Object>>> others = new LinkedHashMap<>();
        for (int i = 0; i < runsAndPegs.length; i += 2) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> pegs = (List<Map<String, Object>>) runsAndPegs[i + 1];
            others.put((String) runsAndPegs[i], pegs);
        }
        return MrpScenarioComparison.againstBaseline("BASE", baseline, others);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> demands(Map<String, Object> comparison) {
        return (List<Map<String, Object>>) comparison.get("demands");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> products(Map<String, Object> comparison) {
        return (List<Map<String, Object>>) comparison.get("products");
    }

    @Test
    public void eachDemandHasTheBaselineRowThenOneRowPerRun() {
        List<Map<String, Object>> rows = demands(against(List.of(peg("SO1", "N", "N", 0, 1000, null)),
                "X", List.of(peg("SO1", "N", "N", 0, 1000, null)), "Y", List.of(peg("SO1", "N", "N", 0, 1000, null))));
        assertEquals(3, rows.size());
        assertEquals("BASE", rows.get(0).get("mrpId"));
        assertEquals("Y", rows.get(0).get("isBaseline"));
        assertNull(rows.get(0).get("differs"), "the baseline differs from nothing");
        assertEquals("X", rows.get(1).get("mrpId"));
        assertEquals("N", rows.get(1).get("differs"));
        assertEquals("Y", rows.get(2).get("mrpId"));
        assertEquals("P", rows.get(2).get("productId"));
    }

    @Test
    public void aLaterAchievableDateDiffersInThatRunOnly() {
        List<Map<String, Object>> rows = demands(against(List.of(peg("SO1", "N", "N", 0, 1000, null)),
                "X", List.of(peg("SO1", "Y", "N", 0, 5000, "MRP_CNST_CAPACITY")),
                "Y", List.of(peg("SO1", "N", "N", 0, 1000, null))));
        assertEquals("Y", rows.get(1).get("differs"));
        assertEquals("Y", rows.get(1).get("isLate"));
        assertEquals("MRP_CNST_CAPACITY", rows.get(1).get("primaryConstraint"));
        assertEquals("N", rows.get(2).get("differs"));
    }

    @Test
    public void aDemandARunHasNoPegForDiffersThereWithNothingPlanned() {
        List<Map<String, Object>> rows = demands(against(
                List.of(peg("SO1", "N", "N", 0, 1000, null), peg("SO2", "N", "N", 0, 1000, null)),
                "X", List.of(peg("SO1", "N", "N", 0, 1000, null))));
        assertEquals(4, rows.size());
        Map<String, Object> so2 = rows.get(3);
        assertEquals("X", so2.get("mrpId"));
        assertEquals("Y", so2.get("differs"));
        assertNull(so2.get("achievable"));
    }

    @Test
    public void aDemandOnlyARunHasShowsAnEmptyBaselineRow() {
        List<Map<String, Object>> rows = demands(against(List.of(), "X", List.of(peg("SO1", "N", "N", 0, 1000,
                null))));
        assertEquals(2, rows.size());
        assertNull(rows.get(0).get("achievable"));
        assertEquals("Y", rows.get(1).get("differs"));
    }

    @Test
    public void aDemandOnSeveralPegsTakesTheLatestDateAndTheSumOfUnmet() {
        Map<String, Object> row = demands(against(List.of(peg("SO1", "N", "N", 0, 1000, null),
                peg("SO1", "Y", "Y", 4, 3000, "MRP_CNST_MATERIAL")))).get(0);
        assertEquals(new Timestamp(3000), row.get("achievable"));
        assertEquals("Y", row.get("isLate"));
        assertEquals("Y", row.get("isShort"));
        assertEquals(0, BigDecimal.valueOf(4).compareTo((BigDecimal) row.get("unmetQuantity")));
        assertEquals("MRP_CNST_MATERIAL", row.get("primaryConstraint"));
    }

    @Test
    public void achievableDatesCompareByDayNotByTheRunsClock() {
        long noon = Timestamp.valueOf("2026-12-10 12:00:00").getTime();
        long secondsLater = noon + 20_000L;
        long nextDay = noon + 24L * 3600L * 1000L;
        List<Map<String, Object>> rows = demands(against(List.of(peg("SO1", "Y", "N", 0, noon, null)),
                "X", List.of(peg("SO1", "Y", "N", 0, secondsLater, null)),
                "Y", List.of(peg("SO1", "Y", "N", 0, nextDay, null))));
        assertEquals("N", rows.get(1).get("differs"), "a run made seconds later dates a late demand seconds later");
        assertEquals(new Timestamp(secondsLater), rows.get(1).get("achievable"));
        assertEquals("Y", rows.get(2).get("differs"), "a day later is a difference");
    }

    @Test
    public void unmetQuantitiesCompareByValue() {
        Map<String, Object> scaled = peg("SO1", "Y", "Y", 0, 1000, null);
        scaled.put("unmetQuantity", new BigDecimal("4.000"));
        List<Map<String, Object>> rows = demands(against(List.of(peg("SO1", "Y", "Y", 4, 1000, null)),
                "X", List.of(scaled)));
        assertEquals("N", rows.get(1).get("differs"));
    }

    @Test
    public void productsAreCountedPerRunAgainstTheBaseline() {
        List<Map<String, Object>> rows = products(against(List.of(peg("SO1", "R1", 10), peg("SO2", "R2", 20)),
                "X", List.of(peg("SO1", "R3", 30), peg("SO2", "R3", 30)), "Y", List.of()));
        assertEquals(3, rows.size());
        assertEquals(2L, rows.get(0).get("requirementCount"));
        assertEquals(0, BigDecimal.valueOf(30).compareTo((BigDecimal) rows.get(0).get("quantity")));
        assertEquals(1L, rows.get(1).get("requirementCount"), "one merged requirement");
        assertEquals("Y", rows.get(1).get("differs"), "same quantity, fewer requirements");
        assertEquals(0L, rows.get(2).get("requirementCount"));
        assertEquals("Y", rows.get(2).get("differs"));
    }

    @Test
    public void productsShowTheirFirstAndLastDateAndDifferWhenTheyMove() {
        List<Map<String, Object>> rows = products(against(
                List.of(peg("SO1", "R1", 10, "2026-12-01 09:00:00"), peg("SO2", "R2", 20, "2026-12-08 09:00:00")),
                "X", List.of(peg("SO1", "R3", 10, "2026-12-01 15:00:00"), peg("SO2", "R4", 20, "2026-12-08 15:00:00")),
                "Y", List.of(peg("SO1", "R5", 10, "2026-12-01 09:00:00"), peg("SO2", "R6", 20, "2026-12-15 09:00:00"))));
        assertEquals(Timestamp.valueOf("2026-12-01 09:00:00"), rows.get(0).get("firstRequiredBy"));
        assertEquals(Timestamp.valueOf("2026-12-08 09:00:00"), rows.get(0).get("lastRequiredBy"));
        assertEquals("N", rows.get(1).get("differs"), "the same days, other hours");
        assertEquals("Y", rows.get(2).get("differs"), "the same count and quantity, a week later");
    }
}
