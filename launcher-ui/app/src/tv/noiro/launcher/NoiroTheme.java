package tv.noiro.launcher;

/** Independent palettes for the Noiro app on this TV. */
enum NoiroTheme {
    CLASSIC("classic", 0xFF0B101A, 0xFF2DAEFF, 0xFF92D6FF, 0xEA151A23, 0xFF161618, 0xFFF5F5F7),
    OCEAN("ocean", 0xFF092027, 0xFF56D8CD, 0xFFACECE6, 0xEA12343B, 0xFF10282E, 0xFFC4EFE9),
    AMBER("amber", 0xFF211711, 0xFFF6BD74, 0xFFFFD6A1, 0xEA382820, 0xFF271C16, 0xFFFFE3BF);

    final String id;
    final int background, highlight, highlightFocused, menu, settingsBackground, settingsFocus;

    NoiroTheme(String id, int background, int highlight, int highlightFocused,
               int menu, int settingsBackground, int settingsFocus) {
        this.id = id;
        this.background = background;
        this.highlight = highlight;
        this.highlightFocused = highlightFocused;
        this.menu = menu;
        this.settingsBackground = settingsBackground;
        this.settingsFocus = settingsFocus;
    }

    static NoiroTheme read(String saved) {
        for (NoiroTheme theme : values()) if (theme.id.equals(saved)) return theme;
        return CLASSIC;
    }

    NoiroTheme next(int direction) {
        NoiroTheme[] choices = values();
        return choices[(ordinal() + Integer.signum(direction) + choices.length) % choices.length];
    }
}
