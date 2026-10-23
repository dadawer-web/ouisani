export function isControlCenterPath(pathname: string): boolean {
  return pathname === "/agent-network"
    || pathname.startsWith("/agent-network/")
  || pathname === "/organizations"
    || pathname.startsWith("/organizations/")
  || pathname === "/operations"
    || pathname.startsWith("/operations/")
    || pathname === "/missions"
    || pathname.startsWith("/missions/")
    || pathname === "/runs"
    || pathname.startsWith("/runs/")
    || pathname === "/approvals"
    || pathname.startsWith("/approvals/")
  || pathname === "/evidence"
    || pathname.startsWith("/evidence/")
  || pathname === "/incidents"
    || pathname.startsWith("/incidents/");
}
