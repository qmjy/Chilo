/*
 * Copyright (c) 2023 QMJY.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *        https://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package io.github.qmjy.mapserver.config;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Contact;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
@OpenAPIDefinition(
        info = @Info(
                title = "Swagger3",
                version = "1.0",
                description = "青罗地图开放接口文档，提供包含但不限于Map离线部署的地图服务接口能力，旨在地图离线部署提供解决方案。",
                contact = @Contact(name = "Shaofeng Liu")
        ),
        tags = @Tag(
                name = Swagger3Config.VTPK_TAG,
                description = "Esri 矢量瓦片包（.vtpk）包内资源的开放接口，这些接口只支持以 .vtpk 结尾且已被服务加载的数据源，按文件名拦截。"
        ),
        externalDocs = @ExternalDocumentation(description = "开源地址", url = "https://github.com/qmjy/Chilo")
)
public class Swagger3Config {

    /**
     * Swagger 文档里「仅 .vtpk 支持」的开放接口专属分组名。
     * 在 {@code MapServerTilesetsRestController} 的对应 {@code @Operation(tags = ...)} 上引用。
     */
    public static final String VTPK_TAG = "VTPK 包内资源（仅 .vtpk）";

    /**
     * springdoc 会把类级 {@code @Tag} 与方法级 {@code @Operation(tags = ...)} 合并，
     * 使专属分组的接口同时出现在「地图瓦片服务管理」下。这里把带 {@link #VTPK_TAG} 的接口
     * 收敛为唯一 tag，实现文档层面的隔离；只影响 OpenAPI 描述，不影响运行时路由。
     *
     * @return 分组隔离用的 OperationCustomizer
     */
    @Bean
    public OperationCustomizer vtpkTagIsolationCustomizer() {
        return (operation, handlerMethod) -> {
            if (operation.getTags() != null && operation.getTags().contains(VTPK_TAG)) {
                operation.setTags(List.of(VTPK_TAG));
            }
            return operation;
        };
    }
}
