import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, render, screen } from "@testing-library/react";
import { UpdateNotice, entryScriptOf, runningEntry } from "./UpdateNotice";

// The shipped bundle, and two builds `orcha update` made on a source install.
const SHIPPED = "/assets/dist/";
const LOCAL_A = "/assets/dist-local/3fa9c1d2-0a1b2c3d/";
const LOCAL_B = "/assets/dist-local/77e0b4aa-9f8e7d6c/";

const shellHtml = (entry: string, base = SHIPPED) =>
  `<!doctype html><html><head><script type="module" crossorigin src="${base}assets/${entry}"></script></head><body><div id="root"></div></body></html>`;

function mountEntry(entry: string | null, base = SHIPPED) {
  document.querySelectorAll("script[data-test-entry]").forEach((s) => s.remove());
  if (!entry) return;
  const s = document.createElement("script");
  s.setAttribute("src", `${base}assets/${entry}`);
  s.setAttribute("data-test-entry", "1");
  document.head.appendChild(s);
}

afterEach(() => {
  cleanup();
  mountEntry(null);
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe("entry bundle detection", () => {
  it("reads the hashed entry from page HTML and from the running page", () => {
    expect(entryScriptOf(shellHtml("index-CEiEV4o9.js"))).toBe("/assets/dist/assets/index-CEiEV4o9.js");
    expect(entryScriptOf('<script type="module" src="/src/main.tsx"></script>')).toBeNull(); // vite dev
    mountEntry("index-AAA111.js");
    expect(runningEntry()).toBe("/assets/dist/assets/index-AAA111.js");
  });

  it("reads the entry of a local build made by `orcha update`", () => {
    expect(entryScriptOf(shellHtml("index-CEiEV4o9.js", LOCAL_A))).toBe(`${LOCAL_A}assets/index-CEiEV4o9.js`);
    mountEntry("index-AAA111.js", LOCAL_B);
    expect(runningEntry()).toBe(`${LOCAL_B}assets/index-AAA111.js`);
    // Not an entry: a build folder name with a path in it, or a file outside assets/.
    expect(entryScriptOf('<script src="/assets/dist-local/a/b/assets/index-X.js"></script>')).toBeNull();
    expect(entryScriptOf('<script src="/assets/dist-local/index-X.js"></script>')).toBeNull();
  });
});

describe("UpdateNotice on a source install", () => {
  const noticeAfterOneCheck = async (running: [string, string], served: [string, string]) => {
    vi.useFakeTimers();
    mountEntry(running[0], running[1]);
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(shellHtml(served[0], served[1]), { status: 200 })));
    render(<UpdateNotice />);
    expect(screen.queryByTestId("update-notice")).toBeNull();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    return screen.queryByTestId("update-notice");
  };

  it("appears when the shipped bundle is replaced by a local build", async () => {
    expect(await noticeAfterOneCheck(["index-OLD.js", SHIPPED], ["index-NEW.js", LOCAL_A])).not.toBeNull();
  });

  it("appears when one local build is replaced by the next", async () => {
    expect(await noticeAfterOneCheck(["index-ONE.js", LOCAL_A], ["index-TWO.js", LOCAL_B])).not.toBeNull();
  });

  it("appears when a pull makes the shipped bundle win over the local build", async () => {
    expect(await noticeAfterOneCheck(["index-ONE.js", LOCAL_A], ["index-PULLED.js", SHIPPED])).not.toBeNull();
  });

  it("appears when only the build folder changes and the file name stays the same", async () => {
    expect(await noticeAfterOneCheck(["index-SAME.js", LOCAL_A], ["index-SAME.js", LOCAL_B])).not.toBeNull();
  });

  it("stays hidden while the same local build is served", async () => {
    expect(await noticeAfterOneCheck(["index-ONE.js", LOCAL_A], ["index-ONE.js", LOCAL_A])).toBeNull();
  });
});

describe("UpdateNotice", () => {
  it("appears when the server serves a newer bundle, and Reload reloads", async () => {
    vi.useFakeTimers();
    mountEntry("index-OLD.js");
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(shellHtml("index-NEW.js"), { status: 200 })));
    render(<UpdateNotice />);
    expect(screen.queryByTestId("update-notice")).toBeNull();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(screen.getByTestId("update-notice")).toHaveTextContent("Embodent was updated");
  });

  it("stays hidden when the bundle is unchanged, on a dev server, or when offline", async () => {
    vi.useFakeTimers();
    mountEntry("index-SAME.js");
    const fetchMock = vi.fn().mockResolvedValue(new Response(shellHtml("index-SAME.js"), { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);
    const { unmount } = render(<UpdateNotice />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(fetchMock).toHaveBeenCalled();
    expect(screen.queryByTestId("update-notice")).toBeNull();
    unmount();

    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("offline")));
    const offline = render(<UpdateNotice />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(screen.queryByTestId("update-notice")).toBeNull();
    offline.unmount();

    mountEntry(null); // dev server: no hashed entry, never polls
    const devFetch = vi.fn();
    vi.stubGlobal("fetch", devFetch);
    render(<UpdateNotice />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(120_000);
    });
    expect(devFetch).not.toHaveBeenCalled();
  });
});
