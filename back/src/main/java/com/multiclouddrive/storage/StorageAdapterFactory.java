package com.multiclouddrive.storage;

import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.StorageType;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 异构存储适配器策略工厂，按存储源类型路由至对应 {@link StorageAdapter} 实现
 */
@Component
public class StorageAdapterFactory {

    /**
     * 已注册的存储适配器不可变列表
     */
    private final List<StorageAdapter> adapters;

    /**
     * 注入全部已注册的存储适配器实现
     *
     * @param adapters 存储适配器集合
     */
    public StorageAdapterFactory(List<StorageAdapter> adapters) {
        this.adapters = adapters == null ? List.of() : List.copyOf(adapters);
    }

    /**
     * 按字符串编码获取对应存储适配器
     *
     * @param sourceType 存储源类型编码
     * @return 匹配的 {@link StorageAdapter} 实例
     * @throws StorageException 类型非法或未注册对应适配器时抛出
     */
    public StorageAdapter getAdapter(String sourceType) {
        return getAdapter(StorageType.fromCode(sourceType));
    }

    /**
     * 按枚举类型获取对应存储适配器
     *
     * @param sourceType 存储源类型枚举
     * @return 匹配的 {@link StorageAdapter} 实例
     * @throws StorageException 类型为空或未注册对应适配器时抛出
     */
    public StorageAdapter getAdapter(StorageType sourceType) {
        if (sourceType == null) {
            throw StorageException.badRequest("存储源类型不能为空");
        }
        for (StorageAdapter adapter : adapters) {
            if (adapter.supports(sourceType)) {
                return adapter;
            }
        }
        throw StorageException.badRequest("未找到已注册的存储源适配器: " + sourceType.name());
    }
}
