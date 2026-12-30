package com.flower.net.ruler.forms.traffic;

import com.flower.net.conntrack.ConnectionFilter;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.SortedList;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.MenuButton;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.layout.AnchorPane;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.prefs.Preferences;

import static com.google.common.base.Preconditions.checkNotNull;

/** Like RawCaptureForm, but shows captured requests aggregated by destination host:port */
public class CaptureStatsForm extends AnchorPane implements CaptureForm {
    final static String CAPTURE_FLAG_PREF = "captureStatsFlagPref";
    final static int DEFAULT_MAX_REQUESTS = 50;

    record EntryKey(String host, int port) {}

    /** Max number of host:port entries */
    @Nullable @FXML TextField maxRequests;
    @Nullable @FXML CheckBox captureRequestsCheckBox;
    @Nullable @FXML TableView<CaptureStatsEntry> capturedRequestsTable;
    @Nullable @FXML TableColumn<CaptureStatsEntry, Number> lastAccessColumn;
    /** Entries in creation order. Changes to an entry's values don't move it in the table: see resort() */
    final ObservableList<CaptureStatsEntry> capturedRequests = FXCollections.observableArrayList();
    /** The table's view of the entries, in the sort order the user picked */
    final SortedList<CaptureStatsEntry> sortedEntries = new SortedList<>(capturedRequests);
    final Map<EntryKey, CaptureStatsEntry> entriesByKey = new HashMap<>();
    /** Requests from connection threads waiting for the UI thread */
    final UiBatcher<CapturedRequest> pendingCaptures = new UiBatcher<>(this::addCaptures);
    @Nullable @FXML MenuButton captureFilterMenuButton;
    @Nullable @FXML CheckMenuItem matchedAllowedMenuItem;
    @Nullable @FXML CheckMenuItem matchedProhibitedMenuItem;
    @Nullable @FXML CheckMenuItem unmatchedAllowedMenuItem;
    @Nullable @FXML CheckMenuItem unmatchedProhibitedMenuItem;
    @Nullable ConnectionFilter connectionFilter;
    /** Mirrors the capture checkbox so connection threads can skip work without touching the UI */
    volatile boolean captureEnabled;

    final Preferences preferences;

    /** @param preferences the app's node to keep the capture flag in */
    public CaptureStatsForm(Preferences preferences) {
        this.preferences = preferences;
        FXMLLoader fxmlLoader = new FXMLLoader(getClass().getResource("CaptureStatsForm.fxml"));
        fxmlLoader.setRoot(this);
        fxmlLoader.setController(this);

        try {
            fxmlLoader.load();
        } catch (IOException exception) {
            throw new RuntimeException(exception);
        }

        TableView<CaptureStatsEntry> table = checkNotNull(capturedRequestsTable);
        table.setItems(sortedEntries);
        // Replaces the default policy, which only accepts a SortedList bound to the table's comparator
        table.setSortPolicy(sortedTable -> {
            resort();
            return true;
        });
        AccessRowStyle.installObservable(table, CaptureStatsEntry::accessProperty);
        // Most recently accessed first (sortType is DESCENDING in FXML)
        table.getSortOrder().add(checkNotNull(lastAccessColumn));

        checkNotNull(lastAccessColumn).setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(@Nullable Number timestamp, boolean empty) {
                super.updateItem(timestamp, empty);
                setText(empty || timestamp == null ? null : CapturedRequest.formatTimestamp(timestamp.longValue()));
            }
        });

        checkNotNull(maxRequests).setTextFormatter(new TextFormatter<String>(
                change -> change.getControlNewText().matches("\\d*") ? change : null));

        CheckBox captureCheckBox = checkNotNull(captureRequestsCheckBox);
        captureCheckBox.setSelected(preferences.getBoolean(CAPTURE_FLAG_PREF, true));
        captureEnabled = captureCheckBox.isSelected();
        captureCheckBox.selectedProperty().addListener((obs, oldValue, newValue) -> {
            captureEnabled = newValue;
            preferences.putBoolean(CAPTURE_FLAG_PREF, newValue);
        });

        captureFilterChange();
    }

    @Override
    public void setConnectionFilter(ConnectionFilter connectionFilter) {
        this.connectionFilter = connectionFilter;
    }

    void withSelectedCapture(BiConsumer<ConnectionFilter, CaptureStatsEntry> action) {
        CaptureStatsEntry capturedRequest = checkNotNull(capturedRequestsTable).getSelectionModel().getSelectedItem();
        if (capturedRequest != null) {
            action.accept(checkNotNull(connectionFilter, "CaptureStatsForm: setConnectionFilter() was not called"),
                    capturedRequest);
        }
    }

    public void allowCapture() {
        withSelectedCapture((filter, request) -> filter.allow(request.getHost(), request.getPort()));
    }

    public void denyCapture() {
        withSelectedCapture((filter, request) -> filter.deny(request.getHost(), request.getPort()));
    }

    public void allowCaptureHost() {
        withSelectedCapture((filter, request) -> filter.allowHost(request.getHost()));
    }

    public void denyCaptureHost() {
        withSelectedCapture((filter, request) -> filter.denyHost(request.getHost()));
    }

    public void allowCapturePort() {
        withSelectedCapture((filter, request) -> filter.allowPort(request.getPort()));
    }

    public void denyCapturePort() {
        withSelectedCapture((filter, request) -> filter.denyPort(request.getPort()));
    }

    public CaptureFilter getCaptureFilter() {
        boolean matchedAllowed = checkNotNull(matchedAllowedMenuItem).isSelected();
        boolean matchedProhibited = checkNotNull(matchedProhibitedMenuItem).isSelected();
        boolean unmatchedAllowed = checkNotNull(unmatchedAllowedMenuItem).isSelected();
        boolean unmatchedProhibited = checkNotNull(unmatchedProhibitedMenuItem).isSelected();

        return new CaptureFilter(matchedAllowed, matchedProhibited, unmatchedAllowed, unmatchedProhibited);
    }

    public void clearCapturedData() {
        capturedRequests.clear();
        entriesByKey.clear();
    }

    /** Removes the selected entry; it reappears (counting from 1) only if the host:port is accessed again */
    public void removeSelectedEntry() {
        CaptureStatsEntry entry = checkNotNull(capturedRequestsTable).getSelectionModel().getSelectedItem();
        if (entry != null) {
            capturedRequests.remove(entry);
            entriesByKey.remove(new EntryKey(entry.getHost(), entry.getPort()));
        }
    }

    /** Thread-safe. Callers may check this before building a CapturedRequest. */
    @Override
    public boolean isCaptureEnabled() {
        return captureEnabled;
    }

    /**
     * Thread-safe: may be called from connection threads. Counts the request towards its host:port entry
     * if capture is on and the filter matches.
     * The caller decides what is worth capturing (e.g. skips re-checks of existing connections, where from == null).
     * Requests reach the table in batches, at most one UI task at a time.
     */
    @Override
    public void addCapture(CapturedRequest capturedRequest) {
        if (!captureEnabled) {
            return;
        }
        pendingCaptures.add(capturedRequest);
    }

    /** UI thread. Same result as adding the requests one at a time, in order. */
    void addCaptures(List<CapturedRequest> batch) {
        // Re-checked: capture may have been turned off while these were queued
        if (!captureEnabled) {
            return;
        }
        CaptureFilter captureFilter = getCaptureFilter();
        List<CapturedRequest> matched = new ArrayList<>(batch.size());
        for (CapturedRequest capturedRequest : batch) {
            if (captureFilter.matchCapturedRecord(capturedRequest.getAccess(), capturedRequest.isRuleMatched())) {
                matched.add(capturedRequest);
            }
        }
        if (CaptureStatsBatch.apply(matched, capturedRequests, entriesByKey, getMaxRequests())) {
            resort();
        }
    }

    /**
     * Sorts the table again by the columns the user picked; selection follows the selected entry. UI thread only.
     * Entries are re-sorted once per batch, not on every change to their values: with a bound comparator and an
     * extractor, the SortedList re-sorted the whole list for each changed entry.
     */
    void resort() {
        Comparator<CaptureStatsEntry> comparator = checkNotNull(capturedRequestsTable).getComparator();
        // A new comparator instance, even for the same columns, is what makes the SortedList sort again
        sortedEntries.setComparator(comparator == null ? null : new Resort<>(comparator));
    }

    /** A distinct instance per sort request; compares as the table's comparator does */
    static final class Resort<T> implements Comparator<T> {
        final Comparator<T> comparator;

        Resort(Comparator<T> comparator) {
            this.comparator = comparator;
        }

        @Override
        public int compare(T a, T b) {
            return comparator.compare(a, b);
        }
    }

    /** Falls back to the default if the field is empty or out of int range (it only accepts digits) */
    int getMaxRequests() {
        try {
            return Integer.parseInt(checkNotNull(maxRequests).getText());
        } catch (NumberFormatException e) {
            return DEFAULT_MAX_REQUESTS;
        }
    }

    public void captureFilterChange() {
        checkNotNull(captureFilterMenuButton).textProperty().set(getCaptureFilter().toString());
        removeFilteredOutEntries();
    }

    @Override
    public void rulesChanged(RuleEvaluator evaluator) {
        for (CaptureStatsEntry entry : capturedRequests) {
            entry.reevaluate(evaluator.evaluate(entry.getHost(), entry.getPort(), entry.getLastDirection()));
        }
        removeFilteredOutEntries();
        // The filter result column may be the sort column
        resort();
    }

    /** Removes entries whose current result no longer passes the capture filter */
    void removeFilteredOutEntries() {
        CaptureFilter captureFilter = getCaptureFilter();
        capturedRequests.removeIf(entry -> {
            boolean filteredOut = !captureFilter.matchCapturedRecord(entry.getAccess(), entry.isRuleMatched());
            if (filteredOut) {
                entriesByKey.remove(new EntryKey(entry.getHost(), entry.getPort()));
            }
            return filteredOut;
        });
    }
}
