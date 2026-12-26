package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Workflow.RunState;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * 负责 .software-studio/run-state.json 的原子读写，供轻量断点续接与历史失败诊断复用。
 */
@Service
public class RunStateService {
    public static final String FILE_NAME = "run-state.json";
    private final ObjectMapper mapper;

    public RunStateService(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public void save(SoftwareStudioWorkflowData data) {
        if (data == null || data.projectPath == null || data.projectPath.isBlank()) {
            return;
        }
        RunState state = new RunState(
                RunState.CURRENT_SCHEMA_VERSION,
                data.developmentModelTurnsUsed,
                data.developmentToolCallsUsed,
                data.lastCheckpointHash,
                data.lastVerificationFailure,
                data.success);
        Path target = Path.of(data.projectPath).toAbsolutePath().normalize()
                .resolve(".software-studio").resolve(FILE_NAME);
        try {
            Files.createDirectories(target.getParent());
            String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(state) + System.lineSeparator();
            Path tmp = target.resolveSibling(FILE_NAME + ".tmp-" + UUID.randomUUID());
            try {
                Files.writeString(tmp, json, StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to persist run-state.json", e);
        }
    }

    public RunState load(Path projectRoot) {
        Path file = projectRoot.toAbsolutePath().normalize().resolve(".software-studio").resolve(FILE_NAME);
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            return RunState.initial();
        }
        try {
            return mapper.readValue(file.toFile(), RunState.class);
        } catch (IOException e) {
            return RunState.initial();
        }
    }
}
