val grpcVersion = "1.86.0"
val coroutinesVersion = "1.11.0"
val nimbusVersion = "10.11"
val slf4jVersion = "2.0.17"
val httpClient5Version = "5.6.5"
val jacksonVersion = "3.1.8"
val jacksonAnnotationsVersion = "2.21"
val mockkVersion = "1.14.12"

dependencies {
    api(platform("io.grpc:grpc-bom:$grpcVersion"))
    api("io.grpc:grpc-api")
    api("io.grpc:grpc-stub")
    implementation("io.grpc:grpc-netty-shaded")

    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
    api("com.nimbusds:nimbus-jose-jwt:$nimbusVersion")

    api("tools.jackson.core:jackson-databind:$jacksonVersion")
    api("tools.jackson.module:jackson-module-kotlin:$jacksonVersion")
    api("com.fasterxml.jackson.core:jackson-annotations:$jacksonAnnotationsVersion")

    implementation("org.apache.httpcomponents.client5:httpclient5:$httpClient5Version")
    api("org.slf4j:slf4j-api:$slf4jVersion")

    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")
    testImplementation("io.grpc:grpc-inprocess")
    testImplementation("io.mockk:mockk:$mockkVersion")
    testImplementation("ch.qos.logback:logback-classic")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
