export const TRAY_KEY = "dw_review_tray";

export function clearReviewTrays(): void {
  try {
    const storage = window.localStorage;
    const keys: string[] = [];
    for (let index = 0; index < storage.length; index += 1) {
      const key = storage.key(index);
      if (key && key.startsWith(`${TRAY_KEY}:`)) keys.push(key);
    }
    keys.forEach((key) => storage.removeItem(key));
  } catch {
  }
}
