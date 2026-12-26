package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ProjectContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectProfile;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectQualityPolicyResult;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectScaffoldSpec;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectStructure;
import com.core.multiAgentSoftwareStudio.Model.Generation.SourceCode;
import com.core.multiAgentSoftwareStudio.Model.Workflow.FailureKind;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowJournalEntry;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * V2 精简工作流共享状态：仅保留活跃主链所需的规划、脚手架、磁盘产物与权威验证结果。
 */
public class SoftwareStudioWorkflowData implements Serializable {
    private static final long serialVersionUID = 2L;

    public String userRequest = "";
    public String projectPath;
    public String behaviorCheckId;

    public PrdDocument prd;
    public PlanningDesign planningDesign;
    public ProjectStructure structure;
    public ProjectContract contract;
    public ProjectProfile projectProfile;
    public ProjectScaffoldSpec scaffoldSpec;
    public SandboxExecutionResult scaffoldBuild;

    public List<SourceCode> codes = new ArrayList<>();
    public List<String> validationWarnings = new ArrayList<>();
    public List<WorkflowJournalEntry> runJournal = new ArrayList<>();

    public int developmentModelTurnsUsed;
    public int developmentToolCallsUsed;
    public int currentAttempt = 1;

    public String executionResult;
    public String testResult;
    public String pendingErrorType;
    public FailureKind pendingFailureKind = FailureKind.NONE;
    public VerificationResult verificationResult = VerificationResult.empty();
    public ProjectQualityPolicyResult qualityPolicyResult = ProjectQualityPolicyResult.empty();

    public String lastCheckpointHash;
    public String lastCheckpointSnapshotPath;
    public String lastCheckpointReportPath;
    public String lastVerificationFailure = "";
    public boolean finalVerificationStarted;
    public boolean success;

    public SoftwareStudioWorkflowData() {
    }

    public SoftwareStudioWorkflowData(String userRequest) {
        this.userRequest = userRequest == null ? "" : userRequest;
    }
}
