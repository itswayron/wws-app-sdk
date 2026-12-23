val springBootVersion = "4.2.0"

dependencies {
    api(project(":wws-app-core"))
    api(project(":wws-app-auth"))
    compileOnly(project(":wws-app-spring-boot-starter"))
    api(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))

    compileOnly("org.springframework.boot:spring-boot-starter-test")
    compileOnly("org.springframework.boot:spring-boot-starter-webmvc")
    compileOnly("org.springframework.boot:spring-boot-starter-webmvc-test")
    compileOnly("org.springframework.boot:spring-boot-starter-security")
    compileOnly("org.springframework.boot:spring-boot-starter-security-test")
}
