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

import java.sql.Timestamp;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.Predicate;

import org.apache.ofbiz.base.util.UtilDateTime;

/**
 * Which aggregation bucket a due date falls in (OFBIZ-13788). A bucket decides only which demands share a batch; it
 * dates nothing.
 *
 * <p>Day buckets count working days from the first working day on or after the run date, N to a bucket. A stretch of
 * consecutive non-working days - a weekend, a holiday - is a bucket of its own between them, so a weekend's quantity
 * never joins the working day before it and holds back that day's orders. Week buckets count calendar weeks from the
 * week the run date falls in, N to a bucket, a week starting on the first day of the given locale's week; a
 * non-working day belongs to its week. A demand due before the run is in the first bucket, the soonest the plan can
 * serve it.</p>
 *
 * <p>Whether a day works is handed in, so the rule can be read and tested without a database.</p>
 */
public final class MrpBatchBuckets {

    private final boolean byWeek;
    private final int periods;
    private final Timestamp runMoment;
    private final Locale weekLocale;
    /** The start of the week the run date falls in, where week buckets are counted from. */
    private final Timestamp firstWeek;
    /** Midnight of each working day from the first on or after the run date, in order; empty for week buckets. */
    private final List<Timestamp> workingDays = new ArrayList<>();

    /**
     * The buckets of one run.
     *
     * @param byWeek true for calendar-week buckets, false for working-day buckets
     * @param periods how many working days, or weeks, one bucket covers; 1 or more
     * @param runMoment the run's start: what is due before it falls in the first bucket
     * @param lastDue the latest due date the run will ask about; the days are read up to its day
     * @param worksOn whether the calendar gives a day, named by its midnight, any working time - its week as the
     *        capacity ledger reads it, a holiday ({@code TechDataCalendarExcDay}) included; null when there is no
     *        calendar, or none with a working week, so every day works; not read for week buckets
     * @param weekLocale the locale whose first day of the week starts a calendar week
     */
    public MrpBatchBuckets(boolean byWeek, int periods, Timestamp runMoment, Timestamp lastDue,
            Predicate<Timestamp> worksOn, Locale weekLocale) {
        this.byWeek = byWeek;
        this.periods = periods;
        this.runMoment = runMoment;
        this.weekLocale = weekLocale;
        this.firstWeek = UtilDateTime.getWeekStart(runMoment, TimeZone.getDefault(), weekLocale);
        if (byWeek) {
            return;
        }
        Timestamp lastDay = UtilDateTime.getDayStart(lastDue == null || lastDue.before(runMoment) ? runMoment : lastDue);
        for (Timestamp day = UtilDateTime.getDayStart(runMoment); !day.after(lastDay); day = UtilDateTime.getNextDayStart(day)) {
            if (worksOn == null || worksOn.test(day)) {
                workingDays.add(day);
            }
        }
    }

    /**
     * The bucket a due date falls in: a working-day or week bucket numbered from 0, or, for working-day buckets, a
     * stretch of non-working days numbered below 0, one number per stretch, so it never shares a working day's bucket.
     *
     * @param due a demand's own due moment, as stored
     */
    public int bucketOf(Timestamp due) {
        if (due.before(runMoment)) {
            return 0;
        }
        if (byWeek) {
            Timestamp week = UtilDateTime.getWeekStart(due, TimeZone.getDefault(), weekLocale);
            return (int) (ChronoUnit.WEEKS.between(firstWeek.toLocalDateTime(), week.toLocalDateTime()) / periods);
        }
        // Not found, the search answers -(insertion point) - 1: the same number for every non-working day between
        // the same two working days, and for no other day.
        int index = Collections.binarySearch(workingDays, UtilDateTime.getDayStart(due));
        return index >= 0 ? index / periods : index;
    }
}
