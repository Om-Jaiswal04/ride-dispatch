plugins {
    id("rd.java-library")
}

description = "Live driver state in Redis: key schema and the Lua scripts that are the only way to change it."

dependencies {
    api(project(":platform:common-domain"))
    api(libs.spring.boot.starter.data.redis)

    testImplementation(project(":platform:common-test"))
}
