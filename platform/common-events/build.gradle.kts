plugins {
    id("rd.java-library")
}

description = "Event envelope, topic names and header conventions shared by every producer and consumer."

dependencies {
    implementation(project(":platform:common-domain"))

    testImplementation(libs.jackson.databind)
}
