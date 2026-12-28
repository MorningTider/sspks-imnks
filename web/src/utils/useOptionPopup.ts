import { computed, watch, type Ref } from "vue";

// 弹层跟随触发器所在的对话框，避免被滚动容器裁切，也不脱离模态框的可交互范围。
export function useOptionPopup(
    anchor: Ref<HTMLElement | undefined | null>,
    menu: Ref<HTMLElement | undefined | null>,
    close: () => void,
) {
    const target = computed(() => anchor.value?.closest("dialog") ?? "body");

    watch(
        [anchor, menu],
        ([input, list], _, cleanup) => {
            if (!input || !list) return;
            const viewport = window.visualViewport;
            const gap = 5;
            const edge = 8;

            const position = () => {
                const rect = input.getBoundingClientRect();
                const width =
                    viewport?.width ?? document.documentElement.clientWidth;
                const height = viewport?.height ?? window.innerHeight;
                const start = (viewport?.offsetLeft ?? 0) + edge;
                const end = start + width - 2 * edge;
                const top = (viewport?.offsetTop ?? 0) + edge;
                const bottom = top + height - 2 * edge;
                const above = rect.top - gap - top;
                const below = bottom - rect.bottom - gap;
                if (
                    !rect.width ||
                    !rect.height ||
                    rect.bottom <= top ||
                    rect.top >= bottom ||
                    rect.right <= start ||
                    rect.left >= end ||
                    Math.max(above, below) < 32
                ) {
                    close();
                    return;
                }

                const style = list.style;
                style.minWidth = Math.min(rect.width, end - start) + "px";
                style.maxWidth =
                    Math.min(Math.max(rect.width, 448), end - start) + "px";
                style.width = "max-content";
                style.maxHeight =
                    Math.min(320, height * 0.45, Math.max(above, below)) + "px";
                const size = list.getBoundingClientRect();
                style.left =
                    Math.max(start, Math.min(rect.left, end - size.width)) +
                    "px";
                style.top =
                    (size.height > below && above > below
                        ? rect.top - gap - size.height
                        : rect.bottom + gap) + "px";
            };

            // 新浏览器进入顶层。旧浏览器保留 Teleport 和固定定位。
            list.showPopover?.();
            position();
            const observer = new ResizeObserver(position);
            observer.observe(input);
            observer.observe(list);
            const visibility = new IntersectionObserver(([entry]) => {
                if (!entry.isIntersecting) close();
            });
            visibility.observe(input);
            function onScroll(event: Event) {
                if (event.target !== list) position();
            }
            window.addEventListener("scroll", onScroll, true);
            window.addEventListener("resize", position);
            viewport?.addEventListener("resize", position);
            viewport?.addEventListener("scroll", position);
            cleanup(() => {
                observer.disconnect();
                visibility.disconnect();
                window.removeEventListener("scroll", onScroll, true);
                window.removeEventListener("resize", position);
                viewport?.removeEventListener("resize", position);
                viewport?.removeEventListener("scroll", position);
            });
        },
        { flush: "post" },
    );
    return { target };
}
