package com.multiclouddrive.throttle.core;

/**
 * 单调时钟抽象，为动态令牌桶与滑动窗口吞吐观测器提供纳秒级时间源
 */
@FunctionalInterface
public interface NanoClock {

    /**
     * 获取当前单调时钟读数（纳秒）；该值仅用于差值计算，不代表墙上时间
     *
     * @return 单调纳秒时间戳
     */
    long nanoTime();

    /**
     * 返回基于 JVM {@link System#nanoTime()} 的默认系统单调时钟
     *
     * @return 默认系统单调时钟实例
     */
    static NanoClock systemClock() {
        return System::nanoTime;
    }
}
