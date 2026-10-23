import { BrowserRouter, Navigate, Route, Routes } from "react-router-dom";
import AgentNetwork from "@/components/AgentNetwork";
import ApprovalEvidence from "@/components/ApprovalEvidence";
import MissionWizard from "@/components/MissionWizard";
import OrganizationWorkspace from "@/components/OrganizationWorkspace";
import OrganizationOperations from "@/components/OrganizationOperations";
import RunControl from "@/components/RunControl";
import IncidentCenter from "@/components/IncidentCenter";

export function ControlCenterRouteTable() {
  return (
    <Routes>
      <Route path="/agent-network" element={<AgentNetwork />} />
      <Route path="/organizations" element={<OrganizationWorkspace />} />
      <Route path="/organizations/:organizationId" element={<OrganizationWorkspace />} />
      <Route path="/operations" element={<OrganizationOperations />} />
      <Route path="/organizations/:organizationId/operations" element={<OrganizationOperations />} />
      <Route path="/missions" element={<MissionWizard />} />
      <Route path="/missions/new" element={<MissionWizard />} />
      <Route path="/missions/:missionId" element={<MissionWizard />} />
      <Route path="/runs" element={<RunControl />} />
      <Route path="/runs/new" element={<RunControl />} />
      <Route path="/runs/:runId" element={<RunControl />} />
      <Route path="/approvals" element={<ApprovalEvidence />} />
      <Route path="/runs/:runId/approvals" element={<ApprovalEvidence />} />
      <Route path="/evidence" element={<ApprovalEvidence />} />
      <Route path="/runs/:runId/evidence" element={<ApprovalEvidence />} />
      <Route path="/incidents" element={<IncidentCenter />} />
      <Route path="/incidents/:incidentId" element={<IncidentCenter />} />
      <Route path="*" element={<Navigate to="/agent-network" replace />} />
    </Routes>
  );
}

/**
 * The legacy App keeps its existing surface switch. This nested router owns
 * only the new Control Center paths, so the Chat/Tools compatibility surface
 * remains untouched.
 */
export default function ControlCenterRoutes() {
  return (
    <BrowserRouter>
      <ControlCenterRouteTable />
    </BrowserRouter>
  );
}
