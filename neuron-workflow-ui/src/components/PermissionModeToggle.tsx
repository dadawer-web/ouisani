import { Loader2, ShieldAlert, ShieldCheck } from "lucide-react";
import { usePermissionStore } from "@/store/permissionStore";
import { useWorkflowStore } from "@/store/workflowStore";
import { cn } from "@/lib/utils";

/** Frontend switch for the authenticated, session-scoped no-confirm mode. */
export default function PermissionModeToggle() {
  const bypassEnabled = usePermissionStore((state) => state.bypassEnabled);
  const modeLoading = usePermissionStore((state) => state.modeLoading);
  const setBypassEnabled = usePermissionStore((state) => state.setBypassEnabled);

  const toggle = async () => {
    if (modeLoading) return;
    const next = !bypassEnabled;
    const ok = await setBypassEnabled(next);
    useWorkflowStore.getState().showToast(
      ok
        ? next
          ? "免确认模式已开启：普通工具将自动执行"
          : "免确认模式已关闭：恢复工具审批"
        : "权限模式切换失败，请检查后端连接",
      ok ? "success" : "error",
    );
  };

  return (
    <button
      type="button"
      onClick={toggle}
      disabled={modeLoading}
      aria-pressed={bypassEnabled}
      aria-label={bypassEnabled ? "关闭免确认模式" : "开启免确认模式"}
      title={bypassEnabled
        ? "免确认模式已开启，点击恢复审批"
        : "开启免确认模式：普通工具调用不再弹出审批"}
      data-testid="permission-mode-toggle"
      className={cn(
        "inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-[10px] font-bold transition-all",
        bypassEnabled
          ? "bg-error-container/40 text-error ring-1 ring-error/40 hover:bg-error-container/60"
          : "bg-surface-container-high text-outline hover:bg-surface-container-highest hover:text-on-surface",
        modeLoading && "cursor-wait opacity-70",
      )}
    >
      {modeLoading ? (
        <Loader2 className="h-3.5 w-3.5 animate-spin" />
      ) : bypassEnabled ? (
        <ShieldAlert className="h-3.5 w-3.5" />
      ) : (
        <ShieldCheck className="h-3.5 w-3.5" />
      )}
      <span className="hidden sm:inline">{bypassEnabled ? "免确认中" : "免确认"}</span>
    </button>
  );
}
