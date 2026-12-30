package com.flower.net.ruler.forms.traffic;

import javafx.scene.control.CheckBox;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;

import java.util.ArrayList;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The benchmark's only window into Ruler's package-private state: it configures a {@link TrafficControlForm} the way
 * a user would through its controls, and reads back what the form shows. If an optimization renames or restructures
 * these internals, this is the one benchmark class to update. UI thread only.
 */
public final class BenchmarkAccess {
    private BenchmarkAccess() { }

    /** What the user would set in the Traffic Control tab. */
    public record Settings(String filteringMode, boolean allowDirectIp, String autoAdd,
                           boolean statsCapture, int statsLimit, boolean rawCapture, int rawLimit) { }

    public static final String MODE_ALLOW = TrafficControlForm.ALLOW;
    public static final String AUTO_ADD_NONE = TrafficControlForm.AUTO_ADD_NONE;
    public static final String AUTO_ADD_ALLOW = TrafficControlForm.AUTO_ADD_ALLOW;

    public static void configure(TrafficControlForm form, Settings settings) {
        checkNotNull(form.filteringModeComboBox).setValue(settings.filteringMode());
        checkNotNull(form.allowDirectIpAccessCheckBox).setSelected(settings.allowDirectIp());
        checkNotNull(form.autoAddComboBox).setValue(settings.autoAdd());
        // A fresh, empty, active list, selected: the auto-add target
        form.newRuleList();

        CaptureStatsForm stats = statsForm(form);
        setCapture(stats.captureRequestsCheckBox, stats.maxRequests, settings.statsCapture(), settings.statsLimit());
        RawCaptureForm raw = rawForm(form);
        setCapture(raw.captureRequestsCheckBox, raw.maxRequests, settings.rawCapture(), settings.rawLimit());
    }

    private static void setCapture(@javax.annotation.Nullable CheckBox checkBox,
                                   @javax.annotation.Nullable TextField limit, boolean enabled, int max) {
        checkNotNull(limit).setText(Integer.toString(max));
        checkNotNull(checkBox).setSelected(enabled);
    }

    /** Shows the given capture tab, as a user watching it would. */
    public static void showCaptureTab(TrafficControlForm form, boolean raw) {
        checkNotNull(form.captureTabPane).getSelectionModel().select(raw ? 1 : 0);
    }

    static CaptureStatsForm statsForm(TrafficControlForm form) {
        for (CaptureForm captureForm : form.captureForms) {
            if (captureForm instanceof CaptureStatsForm stats) {
                return stats;
            }
        }
        throw new IllegalStateException("no Capture Stats tab");
    }

    static RawCaptureForm rawForm(TrafficControlForm form) {
        for (CaptureForm captureForm : form.captureForms) {
            if (captureForm instanceof RawCaptureForm raw) {
                return raw;
            }
        }
        throw new IllegalStateException("no Raw Capture tab");
    }

    /** Empties both capture tables, as their Clear buttons do. */
    public static void clearCaptures(TrafficControlForm form) {
        statsForm(form).clearCapturedData();
        rawForm(form).clearCapturedData();
    }

    /** The form's own counters, as they stand now. */
    public record Counters(long total, long allowed, long prohibited) { }

    public static Counters counters(TrafficControlForm form) {
        return new Counters(form.totalConnections.get(), form.allowedConnections.get(),
                form.prohibitedConnections.get());
    }

    /** One row of the Capture Stats table. */
    public record StatsRow(String host, int port, long count) { }

    public static List<StatsRow> statsRows(TrafficControlForm form) {
        List<StatsRow> rows = new ArrayList<>();
        for (CaptureStatsEntry entry : statsForm(form).capturedRequests) {
            rows.add(new StatsRow(entry.getHost(), entry.getPort(), entry.getCount()));
        }
        return rows;
    }

    /** One row of the Raw Capture table, oldest first. */
    public record RawRow(String host, int port) { }

    public static List<RawRow> rawRows(TrafficControlForm form) {
        List<RawRow> rows = new ArrayList<>();
        for (CapturedRequest request : rawForm(form).capturedRequests) {
            rows.add(new RawRow(request.getHost(), request.getPort()));
        }
        return rows;
    }

    /** Selects the top displayed row of a capture table; returns the selected item, or null if the table is empty. */
    public static @javax.annotation.Nullable Object selectTopRow(TrafficControlForm form, boolean stats) {
        TableView<?> table = checkNotNull(stats ? statsForm(form).capturedRequestsTable : rawForm(form).capturedRequestsTable);
        if (table.getItems().isEmpty()) {
            return null;
        }
        table.getSelectionModel().select(0);
        return table.getSelectionModel().getSelectedItem();
    }

    /**
     * Whether a row selected earlier is still selected: "none" if nothing was selected, "evicted" if the row is gone,
     * "kept" if it is still the selected row, "lost" otherwise.
     */
    public static String selectionState(TrafficControlForm form, boolean stats, @javax.annotation.Nullable Object selected) {
        if (selected == null) {
            return "none";
        }
        TableView<?> table = checkNotNull(stats ? statsForm(form).capturedRequestsTable : rawForm(form).capturedRequestsTable);
        if (!table.getItems().contains(selected)) {
            return "evicted";
        }
        return table.getSelectionModel().getSelectedItem() == selected
                && table.getSelectionModel().getSelectedItems().size() == 1 ? "kept" : "lost";
    }

    /** Rows of the Capture Stats table as displayed that are out of the default order (most recent access first). */
    public static int statsRowsOutOfOrder(TrafficControlForm form) {
        List<CaptureStatsEntry> displayed = checkNotNull(statsForm(form).capturedRequestsTable).getItems();
        int outOfOrder = 0;
        for (int i = 1; i < displayed.size(); i++) {
            if (displayed.get(i).getLastAccess() > displayed.get(i - 1).getLastAccess()) {
                outOfOrder++;
            }
        }
        return outOfOrder;
    }

    /** What saving the rule lists and reading them back gave. */
    public record Persisted(List<String> errors, int savedRules, int reloadedRules) { }

    /**
     * Saves the rule lists as the application does, reads them back from the same preferences node, and counts the
     * address rules of the auto-add target list in both.
     */
    public static Persisted persistAndReload(TrafficControlForm form) {
        RuleListForm target = checkNotNull(form.selectedRuleList, "no rule list selected");
        List<String> errors = form.persistRuleLists();
        int reloaded = -1;
        for (RuleListForm list : RuleListsPreferences.load(RuleListsPreferences.node(form.preferences))) {
            if (list.getListName().equals(target.getListName())) {
                reloaded = list.getRules().addressRecords().size();
            }
        }
        return new Persisted(errors, target.getRules().addressRecords().size(), reloaded);
    }

    /** Address rules in the selected (auto-add target) list. */
    public static int targetListAddressRules(TrafficControlForm form) {
        RuleListForm target = checkNotNull(form.selectedRuleList, "no rule list selected");
        return target.getRules().addressRecords().size();
    }
}
