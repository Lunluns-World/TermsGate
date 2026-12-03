package tw527e.termsgate.config;

import net.kyori.adventure.bossbar.BossBar;

/** 醒目提醒設定（Title、ActionBar、BossBar、Sound，皆由 Velocity 代理端直接發送）。 */
public record NotificationConfig(
        boolean titleEnabled,
        int titleFadeInMs,
        int titleStayMs,
        int titleFadeOutMs,
        boolean actionBarEnabled,
        boolean bossBarEnabled,
        BossBar.Color bossBarColor,
        BossBar.Overlay bossBarOverlay,
        boolean soundEnabled,
        String soundName,
        float soundVolume,
        float soundPitch) {

    public static final int DEFAULT_FADE_IN_MS = 300;
    public static final int DEFAULT_STAY_MS = 6_000;
    public static final int DEFAULT_FADE_OUT_MS = 1_000;
    public static final BossBar.Color DEFAULT_BOSS_BAR_COLOR = BossBar.Color.YELLOW;
    public static final BossBar.Overlay DEFAULT_BOSS_BAR_OVERLAY = BossBar.Overlay.PROGRESS;
    public static final String DEFAULT_SOUND_NAME = "minecraft:block.note_block.pling";
    public static final float DEFAULT_SOUND_VOLUME = 1.0f;
    public static final float DEFAULT_SOUND_PITCH = 1.2f;

    public static final NotificationConfig DEFAULT = new NotificationConfig(
            true, DEFAULT_FADE_IN_MS, DEFAULT_STAY_MS, DEFAULT_FADE_OUT_MS,
            true,
            true, DEFAULT_BOSS_BAR_COLOR, DEFAULT_BOSS_BAR_OVERLAY,
            true, DEFAULT_SOUND_NAME, DEFAULT_SOUND_VOLUME, DEFAULT_SOUND_PITCH);
}
