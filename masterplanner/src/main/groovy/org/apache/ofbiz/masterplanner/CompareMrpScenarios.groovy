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
*/
package org.apache.ofbiz.masterplanner

import org.apache.ofbiz.base.util.UtilDateTime
import org.apache.ofbiz.base.util.UtilProperties
import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.condition.EntityCondition
import org.apache.ofbiz.entity.condition.EntityOperator

// The scenarios on offer (Scenario Planning): the current plan of each Facility, mode and rule, proposed and simulated,
// i.e. the latest finished run of each. An earlier run whose header stays because a requirement approved or rejected
// from it remains is a trace, not a plan to compare, and is read on the MRP Log. Each is listed by the name the planner
// gave the run, when there is one, then its facility, mode, rule, kind and start.
// Labels are read here rather than from uiLabelMap, which the decorator only loads after this screen's actions run.
real = UtilProperties.getMessage('MasterPlannerUiLabels', 'ManufacturingMrpScenarioReal', locale)
simulated = UtilProperties.getMessage('MasterPlannerUiLabels', 'ManufacturingMrpSimulation', locale)
baselineMark = UtilProperties.getMessage('MasterPlannerUiLabels', 'ManufacturingMrpScenarioBaselineMark', locale)
started = { run -> UtilDateTime.timeStampToString(run.startDatetime, 'yyyy-MM-dd HH:mm', timeZone, locale) }
kind = { run -> run.isSimulation == 'Y' ? simulated : real }
// Newest first within each Facility, mode and rule, so the first run of each kind met is the current one.
runs = from('MrpRun').select('mrpId', 'mrpName', 'facilityId', 'mrpModeEnumId', 'mrpRuleId', 'isSimulation',
        'startDatetime').where(EntityCondition.makeCondition('endDatetime', EntityOperator.NOT_EQUAL, null))
        .orderBy('facilityId', 'mrpModeEnumId', 'mrpRuleId', '-startDatetime').queryList()
        .unique(false) { run -> [run.facilityId, run.mrpModeEnumId, run.mrpRuleId, run.isSimulation == 'Y'] }
// How many requirements each run proposed, shown with the run: a run that proposed none, e.g. a facility with nothing
// to plan, can only compare as empty lines, which the planner sees before picking it.
requirementCounts = [:].withDefault { 0 }
MrpIdBatches.of(runs*.mrpId).each { batch ->
    from('RequirementPegging').select('mrpId', 'requirementId').distinct()
            .where(EntityCondition.makeCondition('mrpId', EntityOperator.IN, batch)).queryList()
            .each { peg -> requirementCounts[peg.mrpId]++ }
}
requirementsOf = { run ->
    '(' + UtilProperties.getMessage('MasterPlannerUiLabels', 'ManufacturingMrpScenarioRequirementCount',
            [count: requirementCounts[run.mrpId]], locale) + ')'
}
context.scenarios = runs.collect { run ->
    [mrpId: run.mrpId,
     description: [run.mrpName, run.facilityId, run.mrpModeEnumId, run.mrpRuleId ?: '-', kind(run), started(run),
                   "[${run.mrpId}]", requirementsOf(run)].findAll { it }.join(' ')]
}
// The runs to compare with the baseline: the other runs of its facility, as scenarios are compared within one.
baseline = runs.find { it.mrpId == parameters.baselineMrpId }
context.comparableScenarios = context.scenarios.findAll { scenario ->
    baseline == null || (scenario.mrpId != baseline.mrpId
            && runs.find { it.mrpId == scenario.mrpId }.facilityId == baseline.facilityId)
}
// What names a run on each row: its name, or else its rule, kind and start, which tell two runs of one facility apart.
nameOf = { mrpId ->
    GenericValue picked = runs.find { it.mrpId == mrpId }
    picked == null ? mrpId : (picked.mrpName ?: [picked.mrpRuleId ?: '-', kind(picked), started(picked)].join(' '))
}
// The runs compared with the baseline arrive as one value or, when several are picked, as a list.
compared = parameters.comparedMrpIds
comparableIds = context.comparableScenarios*.mrpId
comparedIds = (compared instanceof Collection ? compared : [compared]).findAll { it in comparableIds }
// The lists stay empty until a baseline and at least one other run are picked.
if (parameters.baselineMrpId && comparedIds) {
    comparison = MrpScenarioComparison.compareWithBaseline(delegator, parameters.baselineMrpId, comparedIds)
    context.comparison = comparison
    scenarioOf = { row -> nameOf(row.mrpId) + (row.isBaseline == 'Y' ? " ${baselineMark}" : '') }
    context.productLines = comparison.products.collect { row -> row + [scenario: scenarioOf(row)] }
    context.demandLines = comparison.demands.collect { row -> row + [scenario: scenarioOf(row)] }
}
