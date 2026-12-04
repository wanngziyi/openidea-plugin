package io.openidea.sql.fixture;

public final class BootMain {
    public static void main(String[] args) throws Exception {
        if (!BootMain.class.getClassLoader().getClass().getName().contains("LaunchedURLClassLoader")
            && Boolean.getBoolean("fixture.expectBootLoader")) {
            throw new AssertionError("not running in the Spring Boot nested JAR loader");
        }
        Main.main(args);
    }
}
