export type MetricPoint = { at: number; [key: string]: number | null };
export type MetricLine = readonly [
    key: string,
    label: string,
    format: (n: number) => string,
    color: string,
];
export const ranges = [15, 30, 60, 0] as const;
export type SampleRange = (typeof ranges)[number];

/** 固定以最后一次采样为右端，离线后仍能查看最后一段历史。0 表示服务端保留的全部记录。 */
export function sampleWindow(samples: MetricPoint[], minutes: SampleRange) {
    if (!minutes || !samples.length) return samples;
    const start = samples[samples.length - 1].at - minutes * 60000;
    return samples.filter((sample) => sample.at >= start);
}

/** 采样间隔并不均匀。悬停时只选实际记录，不为断联区间生成测量值。 */
export function nearestSample(samples: MetricPoint[], fraction: number) {
    if (!samples.length) return undefined;
    const start = samples[0].at;
    const at = start + fraction * (samples[samples.length - 1].at - start);
    return samples.reduce((best, next) =>
        Math.abs(next.at - at) <= Math.abs(best.at - at) ? next : best,
    );
}

/** 进程与繁忙数共用整数刻度，进程 CPU 允许超过单核，字节按二进制单位选刻度。 */
export function metricAxis(samples: MetricPoint[], key: string) {
    if (key.endsWith("Percent")) {
        const peak = Math.max(100, ...samples.map((s) => s[key] ?? 0));
        return { maximum: Math.ceil(peak / 100) * 100, steps: 4 };
    }
    if (key === "running" || key === "busy" || key.endsWith("Count")) {
        const peak = Math.max(
            0,
            ...samples.map((s) => s[key === "busy" ? "running" : key] ?? 0),
        );
        const steps = peak <= 2 ? 2 : 4;
        return { maximum: Math.max(1, Math.ceil(peak / steps)) * steps, steps };
    }
    const peak = Math.max(0, ...samples.map((s) => s[key] ?? 0));
    if (key === "load1")
        return { maximum: Math.max(1, Math.ceil(peak)), steps: 4 };
    const unit = 1024 ** Math.max(0, Math.floor(Math.log2(peak || 1) / 10));
    const steps = peak <= 2 * unit ? 2 : 4;
    const interval = peak / unit / steps;
    const step = 10 ** Math.max(0, Math.floor(Math.log10(interval || 1)));
    const tick = Math.max(1, Math.ceil(interval / step) * step);
    return { maximum: tick * unit * steps, steps };
}
