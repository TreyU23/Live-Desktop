package com.localassistant.os.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.localassistant.os.config.AssistantProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

class WorkspaceServiceTest {
    @TempDir
    Path root;

    @Test
    void pathsCannotEscapeTheConfiguredRoot() {
        WorkspaceService workspace = workspace();
        assertThatThrownBy(() -> workspace.resolveSafePath("../outside.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("outside the configured workspace");
    }

    @Test
    void fileListingAndReadingStayLocal() throws Exception {
        Files.createDirectories(root.resolve("notes"));
        Files.writeString(root.resolve("notes/hello.txt"), "hello");
        WorkspaceService workspace = workspace();

        assertThat(workspace.listFiles(".", 200)).containsExactly(Path.of("notes/hello.txt").toString());
        assertThat(workspace.readTextFile("notes/hello.txt"))
                .isEqualTo(new WorkspaceService.FileContents(Path.of("notes/hello.txt").toString(), "hello"));
    }

    @Test
    void workspaceReadToolsExcludeEnvironmentAndConventionalDataButKeepTemplatesAndSource() throws Exception {
        Files.writeString(root.resolve(".env"), "secret");
        Files.writeString(root.resolve(".env.local"), "secret");
        Files.writeString(root.resolve(".env.example"), "template");
        Files.createDirectory(root.resolve("data"));
        Files.writeString(root.resolve("data/secret.json"), "private profile");
        Files.writeString(root.resolve("source.java"), "source");
        WorkspaceService workspace = workspace();
        for (String path : new String[] { ".env", ".env.local", "data/secret.json" }) {
            assertThatThrownBy(() -> workspace.readTextFile(path)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> workspace.listFiles("data", 100)).isInstanceOf(IllegalArgumentException.class);
        assertThat(workspace.listFiles(".", 100)).containsExactly(".env.example", "source.java");
        assertThat(workspace.readTextFile(".env.example").content()).isEqualTo("template");
        assertThat(workspace.readTextFile("source.java").content()).isEqualTo("source");
        assertThat(workspace.resolveSafePath("data/approved-write.txt")).isEqualTo(root.resolve("data/approved-write.txt"));
    }

    @Test
    void workspaceToolsRejectOverlappingOrUnavailableRoots() throws Exception {
        Path install = Files.createDirectory(root.resolve("install"));
        Path profiles = Files.createDirectory(root.resolve("profile-parent")).resolve("not-created-yet");
        AssistantProperties properties = new AssistantProperties().overrideInstallRoot(install.toString());
        properties.setDataDir(profiles.toString());

        for (Path location : new Path[] {root, install, Files.createDirectory(install.resolve("sub")),
                profiles.getParent(), root.resolve("missing")}) {
            properties.setWorkspaceRoot(location.toString());
            WorkspaceService workspace = new WorkspaceService(properties);
            assertThatThrownBy(() -> workspace.listFiles(".", 10)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> workspace.resolveWritablePath("notes/test.txt")).isInstanceOf(IOException.class);
        }
        Files.createDirectories(profiles);
        properties.setWorkspaceRoot(profiles.toString());
        assertThatThrownBy(() -> new WorkspaceService(properties).readTextFile("test.txt")).isInstanceOf(IOException.class);

        properties.setWorkspaceRoot("");
        assertThatThrownBy(() -> new WorkspaceService(properties).listFiles(".", 10))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void workspaceReadsAndListingsExcludeCredentialPathsAtEveryDepth() throws Exception {
        Files.createDirectories(root.resolve(".git"));
        Files.writeString(root.resolve(".git/config"), "https://token@example.invalid/repo");
        Files.createDirectories(root.resolve("frontend"));
        Files.writeString(root.resolve("frontend/.env.local"), "API_KEY=secret");
        Files.createDirectories(root.resolve("nested/.aws"));
        Files.writeString(root.resolve("nested/.aws/credentials"), "secret");
        Files.createDirectories(root.resolve("nested/keys"));
        Files.writeString(root.resolve("nested/keys/server.pem"), "private key");
        Files.createDirectories(root.resolve("nested/ssh"));
        Files.writeString(root.resolve("nested/ssh/id_ed25519_work"), "private key");
        Files.createDirectories(root.resolve("notes"));
        Files.writeString(root.resolve("notes/readme.md"), "ordinary note");
        WorkspaceService workspace = workspace();

        for (String path : new String[] {
                ".git/config", "frontend/.env.local", "nested/.aws/credentials", "nested/keys/server.pem",
                "nested/ssh/id_ed25519_work" }) {
            assertThatThrownBy(() -> workspace.readTextFile(path))
                    .as(path).isInstanceOf(IllegalArgumentException.class);
        }
        String notePath = Path.of("notes", "readme.md").toString();
        assertThat(workspace.listFiles(".", 100)).containsExactly(notePath);
        assertThat(workspace.listFiles("notes", 100)).containsExactly(notePath);
        assertThat(workspace.readTextFile("notes/readme.md").content()).isEqualTo("ordinary note");
    }

    @Test
    void writesRefuseLiveDesktopFoldersEnvironmentFilesAndExecutableTypes() throws Exception {
        WorkspaceService workspace = workspace();
        for (String path : new String[] {
                "start.cmd", "START.CMD", "start.cmd.", "start.cmd. ", "tools/run.ps1", "lib/app.jar", "bin/x.dll",
                ".env", ".env.local", "backend/target/.env", "sub/.env", "data/state.json", "native/main.cpp",
                "backend/pom.xml", "frontend/app.js", "scripts/run.txt", ".tools/jdk-21/conf/security/java.security",
                ".git/config", ".github/workflows/x.yml", ".mvn/maven.config", "BACKEND/pom.xml",
                "notes/PROGRA~1.txt", "notes/file.txt:stream", ".",
                // Root files and build, editor and agent files run code on the next build or editor open (#25).
                "pom.xml", "mvnw", "mvnw.cmd", "AGENTS.md", "CLAUDE.md", "package.json", "todo.md",
                ".vscode/settings.json", ".vscode/tasks.json", ".idea/workspace.xml", "notes/.vscode/tasks.json",
                "tools/pom.xml", "web/package.json", "sub/AGENTS.md", "docs/Makefile", "notes/.hidden.txt",
                // Only plain-text types are writable; Windows runs or acts on these when opened or browsed (#26).
                "notes/run.js", "notes/a.url", "notes/a.scf", "notes/a.pif", "notes/a.msc", "notes/a.chm",
                "notes/a.wsc", "notes/a.sct", "notes/a.inf", "notes/a.appref-ms", "notes/a.settingcontent-ms",
                "notes/a.library-ms", "notes/page.html", "notes/a.svg", "notes/noextension", "notes/RUN.JS.",
                // Build, CI, container and runtime config in allowed types runs on the next build (#40).
                "myapp/application.yml", "myapp/application-prod.yaml", "myapp/docker-compose.yml",
                "myapp/docker-compose.override.yml", "myapp/tsconfig.json", "myapp/tsconfig.base.json",
                "ci/azure-pipelines.yml", "web/deno.json", "py/pyproject.toml", "rs/Cargo.toml", "web/vercel.json",
                "web/babel.config.json", "app/compose.yaml" }) {
            assertThatThrownBy(() -> workspace.resolveWritablePath(path))
                    .as(path).isInstanceOf(IllegalArgumentException.class);
        }
        for (String path : new String[] {
                "notes/todo.md", "notes/data.json", "notes/list.csv", "notes/plan.TXT", "notes/cal.ics", "notes/a.yaml" }) {
            assertThat(workspace.resolveWritablePath(path)).as(path).isEqualTo(root.resolve(path));
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void windowsJunctionCannotExposeOrWriteOutsideWorkspace() throws Exception {
        Path workspaceRoot = Files.createDirectory(root.resolve("workspace"));
        Path outside = Files.createDirectory(root.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "outside");
        Files.writeString(workspaceRoot.resolve("inside.txt"), "inside");
        Path junction = workspaceRoot.resolve("escape");
        String command = "New-Item -ItemType Junction -Path '" + junction.toString().replace("'", "''")
                + "' -Target '" + outside.toString().replace("'", "''") + "' -ErrorAction Stop | Out-Null";
        Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command)
                .redirectErrorStream(true).start();
        if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Temporary junction creation timed out.");
        }
        try {
            assertThat(process.exitValue()).as(new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isZero();
            AssistantProperties properties = new AssistantProperties();
            properties.setWorkspaceRoot(workspaceRoot.toString());
            WorkspaceService workspace = new WorkspaceService(properties);
            assertThatThrownBy(() -> workspace.readTextFile("escape/secret.txt")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> workspace.resolveSafePath("escape/new.txt")).isInstanceOf(IllegalArgumentException.class);
            assertThat(workspace.listFiles(".", 200)).containsExactly("inside.txt");
            assertThat(Files.readString(outside.resolve("secret.txt"))).isEqualTo("outside");
        } finally {
            // Delete the link itself; never walk/delete through its target.
            Files.deleteIfExists(junction);
        }
    }

    private WorkspaceService workspace() {
        AssistantProperties properties = new AssistantProperties();
        properties.setWorkspaceRoot(root.toString());
        return new WorkspaceService(properties);
    }
}
