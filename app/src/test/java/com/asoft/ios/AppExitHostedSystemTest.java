package com.asoft.ios;

import static org.junit.Assert.assertSame;

import java.util.Properties;

import org.junit.Test;

/** The app-exit marker must select the log folder belonging to the hosted guest that was running. */
public class AppExitHostedSystemTest {
    @Test
    public void oldMarkersStillMeanIos27() {
        assertSame(HostedSystem.IOS27, AppExit.hostedSystem(null));
        assertSame(HostedSystem.IOS27, AppExit.hostedSystem(new Properties()));
    }

    @Test
    public void currentMarkerSelectsIos16LogFolder() {
        Properties marker = new Properties();
        marker.setProperty(AppExit.HOSTED_SYSTEM, HostedSystem.IOS16.id);
        assertSame(HostedSystem.IOS16, AppExit.hostedSystem(marker));
    }

    @Test
    public void anUnknownMarkerDoesNotBreakRecovery() {
        Properties marker = new Properties();
        marker.setProperty(AppExit.HOSTED_SYSTEM, "unknown-system");
        assertSame(HostedSystem.IOS27, AppExit.hostedSystem(marker));
    }
}
