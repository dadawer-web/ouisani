import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  permissionState: {
    bypassEnabled: false,
    modeLoading: false,
    setBypassEnabled: vi.fn().mockResolvedValue(true),
  },
  showToast: vi.fn(),
}));

vi.mock("@/store/permissionStore", () => ({
  usePermissionStore: (selector: (state: typeof mocks.permissionState) => unknown) => selector(mocks.permissionState),
}));

vi.mock("@/store/workflowStore", () => ({
  useWorkflowStore: {
    getState: () => ({ showToast: mocks.showToast }),
  },
}));

import PermissionModeToggle from "@/components/PermissionModeToggle";

describe("PermissionModeToggle", () => {
  beforeEach(() => {
    mocks.permissionState.bypassEnabled = false;
    mocks.permissionState.modeLoading = false;
    mocks.permissionState.setBypassEnabled.mockReset().mockResolvedValue(true);
    mocks.showToast.mockReset();
  });

  it("requests a session-scoped toggle and reports the result without a network call", async () => {
    render(<PermissionModeToggle />);

    fireEvent.click(screen.getByRole("button", { name: "开启免确认模式" }));

    await waitFor(() => expect(mocks.permissionState.setBypassEnabled).toHaveBeenCalledWith(true));
    expect(mocks.showToast).toHaveBeenCalledWith(
      "免确认模式已开启：普通工具将自动执行",
      "success",
    );
  });
});
