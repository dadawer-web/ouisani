import { describe, expect, it } from "vitest";
import { cn } from "@/lib/utils";

describe("cn", () => {
  it("merges conditional Tailwind classes deterministically", () => {
    const optionalClass = (enabled: boolean) => (enabled ? "hidden" : undefined);

    expect(cn("px-2", "px-4", optionalClass(false))).toBe("px-4");
    expect(cn("text-sm", { "font-bold": true, hidden: false })).toBe("text-sm font-bold");
  });
});
