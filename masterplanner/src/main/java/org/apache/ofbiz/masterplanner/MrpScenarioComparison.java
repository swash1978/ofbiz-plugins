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

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.apache.ofbiz.base.util.UtilDateTime;
import org.apache.ofbiz.base.util.UtilMisc;
import org.apache.ofbiz.entity.Delegator;
import org.apache.ofbiz.entity.GenericEntityException;
import org.apache.ofbiz.entity.GenericValue;
import org.apache.ofbiz.entity.condition.EntityCondition;
import org.apache.ofbiz.entity.condition.EntityOperator;
import org.apache.ofbiz.entity.util.EntityQuery;

/**
 * Scenarios of one Facility against a baseline (Scenario Planning): the planner picks one run as the baseline and any
 * number of others, and sees, per product and requirement type, how many requirements each run raised and how much,
 * and per demand, when each run can serve it, whether it is Late or Short, how much is unmet and what holds it back,
 * each run's row marked where it differs from the baseline's. It only reads what the runs wrote: a run's requirements
 * are those it pegged.
 *
 * <p>A demand is the Sales Order line, the Forecast line, the Production Run, or the requirement it was raised for, as
 * its pegs name it. A demand a run served from what the facility already has raises no requirement, so has no peg
 * there: its row is empty, and differs from a baseline that planned it. A transfer requirement planned at a source is
 * a different requirement in each run, so at a source such a demand shows on rows of its own.</p>
 */
public final class MrpScenarioComparison {

    private static final List<String> DEMAND_FIELDS = List.of("mrpEventTypeId", "orderId", "shipGroupSeqId",
            "orderItemSeqId", "workEffortId", "fromRequirementId", "salesForecastId", "salesForecastDetailId");

    private MrpScenarioComparison() {
    }

    /**
     * Compare runs against a baseline run, read from their pegs and requirements.
     *
     * @param otherMrpIds the runs compared with the baseline, in the order their rows follow its own
     * @return {@code products} and {@code demands}, as {@link #againstBaseline} gives them
     */
    public static Map<String, Object> compareWithBaseline(Delegator delegator, String baselineMrpId,
            List<String> otherMrpIds) throws GenericEntityException {
        Map<String, List<Map<String, Object>>> others = new LinkedHashMap<>();
        for (String mrpId : otherMrpIds) {
            if (!mrpId.equals(baselineMrpId)) {
                others.put(mrpId, pegsOf(delegator, mrpId));
            }
        }
        return againstBaseline(baselineMrpId, pegsOf(delegator, baselineMrpId), others);
    }

    /**
     * The rows of a comparison against a baseline: per product and requirement type, and per demand, the baseline's
     * row and then one row per other run, in the order given.
     *
     * <p>A product row has {@code productId}, {@code requirementTypeId}, {@code mrpId}, {@code requirementCount},
     * {@code quantity}, the {@code firstRequiredBy} and {@code lastRequiredBy} dates of those requirements,
     * {@code isBaseline} and {@code differs}; a demand row has {@code demand}, {@code productId},
     * {@code mrpId}, {@code achievable}, {@code isLate}, {@code isShort}, {@code unmetQuantity},
     * {@code primaryConstraint}, {@code isBaseline} and {@code differs}. {@code differs} is Y or N on another run's row
     * and empty on the baseline's. A demand on several pegs takes the latest achievable date, Late or Short when any peg
     * is, the unmet quantity of all, and the first primary constraint found.</p>
     *
     * @param pegsByRun the top-level pegs of each run, each with its requirement's {@code productId}, its
     *        {@code requiredByDate} as the achievable date, the demand's {@code primaryConstraint}, and for the
     *        counts its {@code requirementId}, {@code requirementTypeId} and {@code requirementQuantity}
     */
    public static Map<String, Object> againstBaseline(String baselineMrpId, List<Map<String, Object>> baselinePegs,
            Map<String, List<Map<String, Object>>> pegsByRun) {
        Map<String, List<Map<String, Object>>> runs = new LinkedHashMap<>();
        runs.put(baselineMrpId, baselinePegs);
        runs.putAll(pegsByRun);
        return UtilMisc.toMap("products", productRows(baselineMrpId, runs), "demands", demandRows(baselineMrpId, runs));
    }

    private static List<Map<String, Object>> demandRows(String baselineMrpId,
            Map<String, List<Map<String, Object>>> runs) {
        Map<String, Map<String, Map<String, Object>>> sidesByRun = new LinkedHashMap<>();
        Map<String, Object> productOf = new LinkedHashMap<>();
        runs.forEach((mrpId, pegs) -> {
            sidesByRun.put(mrpId, byDemand(pegs));
            pegs.forEach(peg -> productOf.putIfAbsent(demandKey(peg), peg.get("productId")));
        });
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, Object> demand : productOf.entrySet()) {
            Map<String, Object> baseline = sidesByRun.get(baselineMrpId).get(demand.getKey());
            for (Map.Entry<String, Map<String, Map<String, Object>>> run : sidesByRun.entrySet()) {
                Map<String, Object> side = run.getValue().get(demand.getKey());
                boolean isBaseline = run.getKey().equals(baselineMrpId);
                Map<String, Object> row = new HashMap<>();
                if (side != null) {
                    row.putAll(side);
                }
                row.put("demand", demand.getKey());
                row.put("productId", demand.getValue());
                row.put("mrpId", run.getKey());
                row.put("isBaseline", isBaseline ? "Y" : "N");
                row.put("differs", isBaseline ? null : Objects.equals(byDay(side), byDay(baseline)) ? "N" : "Y");
                rows.add(row);
            }
        }
        return rows;
    }

    /**
     * A demand's side as it is compared: its achievable date by the day. A late demand is dated from the moment its run
     * started, so two runs made seconds apart date it seconds apart, which is no difference a planner would act on.
     */
    private static Map<String, Object> byDay(Map<String, Object> side) {
        if (side == null || side.get("achievable") == null) {
            return side;
        }
        Map<String, Object> compared = new HashMap<>(side);
        compared.put("achievable", UtilDateTime.getDayStart((Timestamp) side.get("achievable")));
        return compared;
    }

    private static Map<String, Map<String, Object>> byDemand(List<Map<String, Object>> pegs) {
        Map<String, Map<String, Object>> sides = new LinkedHashMap<>();
        for (Map<String, Object> peg : pegs) {
            Map<String, Object> side = sides.computeIfAbsent(demandKey(peg), key -> new HashMap<>(UtilMisc.toMap(
                    "isLate", "N", "isShort", "N", "unmetQuantity", BigDecimal.ZERO)));
            Timestamp achievable = (Timestamp) peg.get("requiredByDate");
            Timestamp latest = (Timestamp) side.get("achievable");
            if (achievable != null && (latest == null || achievable.after(latest))) {
                side.put("achievable", achievable);
            }
            if ("Y".equals(peg.get("isLate"))) {
                side.put("isLate", "Y");
            }
            if ("Y".equals(peg.get("isShort"))) {
                side.put("isShort", "Y");
            }
            if (peg.get("unmetQuantity") != null) {
                side.put("unmetQuantity", ((BigDecimal) side.get("unmetQuantity"))
                        .add((BigDecimal) peg.get("unmetQuantity")));
            }
            if (side.get("primaryConstraint") == null && peg.get("primaryConstraint") != null) {
                side.put("primaryConstraint", peg.get("primaryConstraint"));
            }
        }
        // A sum compares by value, so 4 and 4.000 are the same unmet quantity.
        for (Map<String, Object> side : sides.values()) {
            BigDecimal unmet = (BigDecimal) side.get("unmetQuantity");
            side.put("unmetQuantity", unmet.stripTrailingZeros());
        }
        return sides;
    }

    /** The demand a peg serves, as its identity fields name it. */
    static String demandKey(Map<String, Object> peg) {
        StringBuilder key = new StringBuilder();
        for (String field : DEMAND_FIELDS) {
            if (peg.get(field) != null) {
                key.append(key.length() == 0 ? "" : " ").append(peg.get(field));
            }
        }
        return key.toString();
    }

    /**
     * The pegs a run wrote that serve a demand directly, i.e. at its top level, each with its requirement's product,
     * type, quantity and achievable date, and the demand's primary constraint: the one row marked primary among all of
     * the demand's pegs in the run, which may sit at a component's level.
     */
    private static List<Map<String, Object>> pegsOf(Delegator delegator, String mrpId) throws GenericEntityException {
        List<GenericValue> rows = EntityQuery.use(delegator).from("RequirementPegging").where("mrpId", mrpId)
                .orderBy("planningSequenceNum", "requirementId", "peggingSeqId").queryList();
        List<String> requirementIds = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (GenericValue row : rows) {
            if (seen.add(row.getString("requirementId"))) {
                requirementIds.add(row.getString("requirementId"));
            }
        }
        Map<String, GenericValue> requirements = new HashMap<>();
        Map<String, String> primaryByPeg = new HashMap<>();
        for (List<String> batch : MrpIdBatches.of(requirementIds)) {
            EntityCondition ofBatch = EntityCondition.makeCondition("requirementId", EntityOperator.IN, batch);
            // Only what a scenario line shows of a requirement, not the whole row.
            for (GenericValue requirement : EntityQuery.use(delegator).from("Requirement").select("requirementId",
                    "productId", "requiredByDate", "requirementTypeId", "quantity").where(ofBatch).queryList()) {
                requirements.put(requirement.getString("requirementId"), requirement);
            }
            for (GenericValue constraint : EntityQuery.use(delegator).from(MrpPegging.CONSTRAINT_ENTITY).where(ofBatch,
                    EntityCondition.makeCondition("isPrimary", "Y")).queryList()) {
                primaryByPeg.put(constraint.getString("requirementId") + "|" + constraint.getString("peggingSeqId"),
                        constraint.getString("constraintReasonEnumId"));
            }
        }
        Map<String, String> primaryByDemand = new HashMap<>();
        for (GenericValue row : rows) {
            String primary = primaryByPeg.get(row.getString("requirementId") + "|" + row.getString("peggingSeqId"));
            if (primary != null) {
                primaryByDemand.putIfAbsent(demandKey(row.getAllFields()), primary);
            }
        }
        List<Map<String, Object>> pegs = new ArrayList<>();
        for (GenericValue row : rows) {
            if (row.get("parentRequirementId") != null) {
                continue;
            }
            Map<String, Object> peg = new HashMap<>(row.getAllFields());
            GenericValue requirement = requirements.get(row.getString("requirementId"));
            if (requirement != null) {
                peg.put("productId", requirement.getString("productId"));
                peg.put("requiredByDate", requirement.getTimestamp("requiredByDate"));
                peg.put("requirementTypeId", requirement.getString("requirementTypeId"));
                peg.put("requirementQuantity", requirement.getBigDecimal("quantity"));
            }
            peg.put("primaryConstraint", primaryByDemand.get(demandKey(peg)));
            pegs.add(peg);
        }
        return pegs;
    }

    /** Per product and requirement type, each run's number and quantity of requirements, the baseline's first. */
    private static List<Map<String, Object>> productRows(String baselineMrpId,
            Map<String, List<Map<String, Object>>> runs) {
        Map<String, Map<String, Map<String, Object>>> countsByRun = new LinkedHashMap<>();
        Map<String, Map<String, Object>> productTypes = new TreeMap<>();
        runs.forEach((mrpId, pegs) -> countsByRun.put(mrpId, count(pegs, productTypes)));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> productType : productTypes.entrySet()) {
            Map<String, Object> baseline = countsByRun.get(baselineMrpId).get(productType.getKey());
            for (Map.Entry<String, Map<String, Map<String, Object>>> run : countsByRun.entrySet()) {
                Map<String, Object> counted = run.getValue().get(productType.getKey());
                boolean isBaseline = run.getKey().equals(baselineMrpId);
                Map<String, Object> row = new HashMap<>(productType.getValue());
                row.put("mrpId", run.getKey());
                row.put("requirementCount", counted == null ? 0L : counted.get("requirementCount"));
                row.put("quantity", counted == null ? BigDecimal.ZERO : counted.get("quantity"));
                row.put("firstRequiredBy", counted == null ? null : counted.get("firstRequiredBy"));
                row.put("lastRequiredBy", counted == null ? null : counted.get("lastRequiredBy"));
                row.put("isBaseline", isBaseline ? "Y" : "N");
                row.put("differs", isBaseline ? null : sameCount(counted, baseline) ? "N" : "Y");
                rows.add(row);
            }
        }
        return rows;
    }

    /** Whether two runs raised as many requirements of a product and type, as much, over the same days. */
    private static boolean sameCount(Map<String, Object> a, Map<String, Object> b) {
        long countA = a == null ? 0L : (Long) a.get("requirementCount");
        long countB = b == null ? 0L : (Long) b.get("requirementCount");
        BigDecimal quantityA = a == null ? BigDecimal.ZERO : (BigDecimal) a.get("quantity");
        BigDecimal quantityB = b == null ? BigDecimal.ZERO : (BigDecimal) b.get("quantity");
        return countA == countB && quantityA.compareTo(quantityB) == 0
                && sameDay(dateOf(a, "firstRequiredBy"), dateOf(b, "firstRequiredBy"))
                && sameDay(dateOf(a, "lastRequiredBy"), dateOf(b, "lastRequiredBy"));
    }

    private static Timestamp dateOf(Map<String, Object> counted, String field) {
        return counted == null ? null : (Timestamp) counted.get(field);
    }

    private static boolean sameDay(Timestamp a, Timestamp b) {
        return a == null || b == null ? a == b : UtilDateTime.getDayStart(a).equals(UtilDateTime.getDayStart(b));
    }

    /** One run's requirements counted per product and type, each requirement once; every key seen is noted. */
    private static Map<String, Map<String, Object>> count(List<Map<String, Object>> pegs,
            Map<String, Map<String, Object>> productTypes) {
        Map<String, Map<String, Object>> counts = new HashMap<>();
        Set<Object> seen = new HashSet<>();
        for (Map<String, Object> peg : pegs) {
            if (peg.get("requirementTypeId") == null || !seen.add(peg.get("requirementId"))) {
                continue;
            }
            String key = peg.get("productId") + " " + peg.get("requirementTypeId");
            productTypes.putIfAbsent(key, UtilMisc.toMap("productId", peg.get("productId"), "requirementTypeId",
                    peg.get("requirementTypeId")));
            Map<String, Object> counted = counts.computeIfAbsent(key, k -> new HashMap<>(UtilMisc.toMap(
                    "requirementCount", 0L, "quantity", BigDecimal.ZERO)));
            counted.put("requirementCount", (Long) counted.get("requirementCount") + 1);
            BigDecimal quantity = (BigDecimal) peg.get("requirementQuantity");
            if (quantity != null) {
                counted.put("quantity", ((BigDecimal) counted.get("quantity")).add(quantity));
            }
            // The span of the run's dates for the product, so a plan that moves them shows even at the same quantity.
            Timestamp requiredBy = (Timestamp) peg.get("requiredByDate");
            if (requiredBy != null) {
                Timestamp first = (Timestamp) counted.get("firstRequiredBy");
                Timestamp last = (Timestamp) counted.get("lastRequiredBy");
                if (first == null || requiredBy.before(first)) {
                    counted.put("firstRequiredBy", requiredBy);
                }
                if (last == null || requiredBy.after(last)) {
                    counted.put("lastRequiredBy", requiredBy);
                }
            }
        }
        return counts;
    }
}
