package tv.noiro.launcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The actual app settings navigation; unrelated launcher controls never enter this model. */
final class AppSettingsModel {
    enum Page { MAIN, APPEARANCE }
    enum Row { APPEARANCE, CONFIGURE_HOME, SERVICES, NOIRO_ACCOUNT, ACCOUNT, PROFILES, VIEWING_SYNC, PLEX, PLEX_ROWS,
        WHERE_TO_WATCH, TV_SETTINGS, PLAY_SUPPORTER, PRIVACY, LICENSES, UPDATES,
        LANGUAGE, PLAYER_APPEARANCE, APP_THEME, EMBEDDED_TRANSLATION }

    private static final List<Row> MAIN = Collections.unmodifiableList(Arrays.asList(
            Row.APPEARANCE, Row.SERVICES, Row.NOIRO_ACCOUNT, Row.ACCOUNT, Row.WHERE_TO_WATCH,
            Row.TV_SETTINGS, Row.LICENSES, Row.UPDATES, Row.EMBEDDED_TRANSLATION));
    private static final List<Row> APPEARANCE = Collections.unmodifiableList(Arrays.asList(
            Row.LANGUAGE, Row.PLAYER_APPEARANCE));
    private static final List<Row> APP_FIRST_APPEARANCE = Collections.unmodifiableList(Arrays.asList(
            Row.LANGUAGE, Row.PLAYER_APPEARANCE, Row.APP_THEME));
    private static final List<Row> APP_FIRST = Collections.unmodifiableList(Arrays.asList(
            Row.ACCOUNT, Row.PLEX, Row.PROFILES, Row.CONFIGURE_HOME, Row.VIEWING_SYNC, Row.PLEX_ROWS, Row.APPEARANCE,
            Row.SERVICES, Row.WHERE_TO_WATCH, Row.TV_SETTINGS, Row.LICENSES, Row.EMBEDDED_TRANSLATION));
    private final List<Row> main, appearance;
    private Page page = Page.MAIN;
    private int focus;

    AppSettingsModel() { this(false); }

    AppSettingsModel(boolean appFirst) { this(appFirst, false); }

    AppSettingsModel(boolean appFirst, boolean playDistribution) {
        List<Row> rows = appFirst ? APP_FIRST : MAIN;
        if (playDistribution) {
            rows = new ArrayList<>(rows);
            rows.add(rows.indexOf(Row.LICENSES), Row.PLAY_SUPPORTER);
            rows.add(rows.indexOf(Row.LICENSES), Row.PRIVACY);
            rows = Collections.unmodifiableList(rows);
        }
        main = rows;
        appearance = appFirst ? APP_FIRST_APPEARANCE : APPEARANCE;
    }

    Page page() { return page; }
    List<Row> rows() { return page == Page.MAIN ? main : appearance; }
    int focus() { return focus; }
    Row selected() { return rows().get(focus); }
    static int maximumRows() { return Math.max(APP_FIRST.size(), MAIN.size()) + 2; }

    void focus(int row) {
        focus = Math.max(0, Math.min(rows().size() - 1, row));
    }

    void move(int direction) { focus(focus + Integer.signum(direction)); }

    boolean openSelected() {
        if (selected() != Row.APPEARANCE) return false;
        page = Page.APPEARANCE;
        focus = 0;
        return true;
    }

    boolean back() {
        if (page == Page.MAIN) return false;
        page = Page.MAIN;
        focus = main.indexOf(Row.APPEARANCE);
        return true;
    }

    static String cycle(String[] choices, String current, int direction) {
        if (choices.length == 0) throw new IllegalArgumentException("No settings choices");
        int index = Arrays.asList(choices).indexOf(current);
        if (index < 0) return choices[0];
        return choices[(index + Integer.signum(direction) + choices.length) % choices.length];
    }
}
