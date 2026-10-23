import { fireEvent, render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it } from "vitest";
import ThemeToggle from "@/components/ThemeToggle";

describe("ThemeToggle", () => {
  beforeEach(() => {
    window.localStorage.clear();
    document.documentElement.removeAttribute("data-theme");
  });

  it("renders and toggles local theme state without a network dependency", () => {
    render(<ThemeToggle />);

    const button = screen.getByRole("button", { name: "切换主题" });
    expect(button).toBeInTheDocument();
    expect(button).toHaveAttribute("title", "切换到石墨深色");

    fireEvent.click(button);

    expect(document.documentElement.dataset.theme).toBe("dark");
    expect(window.localStorage.getItem("aios-theme")).toBe("dark");
  });
});
