/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2021 FabricMC
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package net.fabricmc.loom.test.unit

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.gradle.api.Project
import org.gradle.api.plugins.JavaPlugin
import org.intellij.lang.annotations.Language
import spock.lang.IgnoreIf
import spock.lang.Specification

import net.fabricmc.loom.configuration.ide.DefaultRunConfigurationSettings
import net.fabricmc.loom.configuration.ide.RunConfigurationInternal
import net.fabricmc.loom.configuration.ide.idea.IdeaSyncTask
import net.fabricmc.loom.configuration.ide.idea.IntellijRunConfigWriter
import net.fabricmc.loom.test.util.GradleTestUtil
import net.fabricmc.loom.util.Arguments

class IdeaSyncTaskTest extends Specification {
	def "get run configs only includes generated root configs"() {
		given:
		def project = mockJavaProject("root")
		def generatedRun = mockRunConfig(project, "client", "Minecraft Client", true, false)
		def skippedRun = mockRunConfig(project, "server", "Minecraft Server", false, false)

		when:
		def configs = IdeaSyncTask.getRunConfigs(project, [generatedRun, skippedRun])

		then:
		configs.size() == 1
		configs[0].launchFile.get().asFile == new File(project.rootDir, ".idea/runConfigurations/Minecraft_Client.xml")
		configs[0].runConfigXml.get() == expectedRunConfigXml("Minecraft Client", "root.main", "\$PROJECT_DIR\$/run")
		project.file("run").directory
		!project.file("server-run").exists()
	}

	def "get run configs appends subproject path to launch file name"() {
		given:
		def rootProject = mockJavaProject("root")
		def project = mockJavaProject("sub", rootProject)
		def run = mockRunConfig(project, "client", "Minecraft Client", true, false)

		when:
		def configs = IdeaSyncTask.getRunConfigs(project, [run])

		then:
		configs.size() == 1
		configs[0].launchFile.get().asFile == new File(rootProject.rootDir, ".idea/runConfigurations/Minecraft_Client___sub__sub.xml")
		configs[0].runConfigXml.get() == expectedRunConfigXml("Minecraft Client (:sub)", "root.sub.main", "\$PROJECT_DIR\$/sub/run")
		project.file("run").directory
	}

	def "get run configs can prefer gradle run configuration"() {
		given:
		def project = mockJavaProject("root")
		def run = mockRunConfig(project, "client", "Minecraft Client", true, true)

		when:
		def configs = IdeaSyncTask.getRunConfigs(project, [run])

		then:
		configs.size() == 1
		configs[0].launchFile.get().asFile == new File(project.rootDir, ".idea/runConfigurations/Minecraft_Client.xml")
		configs[0].runConfigXml.get() == expectedGradleRunConfigXml("Minecraft Client", ":runClient")
		project.file("run").directory
	}

	def "get run configs uses relative gradle root when IntelliJ project is an enclosing directory"() {
		given:
		def intellijProject = Files.createTempDirectory("loom-idea-sync-").toFile().canonicalFile
		def gradleRoot = new File(intellijProject, "mod")
		gradleRoot.mkdirs()
		def intellijDotIdea = new File(intellijProject, ".idea")
		intellijDotIdea.mkdirs()
		Files.writeString(new File(intellijDotIdea, "workspace.xml").toPath(), "<project version=\"4\"/>")
		def project = mockJavaProjectAt(gradleRoot)
		def run = mockRunConfig(project, "client", "Minecraft Client", true, true)

		when:
		def configs = IdeaSyncTask.getRunConfigs(project, [run])

		then:
		configs.size() == 1
		configs[0].launchFile.get().asFile == new File(gradleRoot, ".idea/runConfigurations/Minecraft_Client.xml")
		configs[0].runConfigXml.get() == expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod")
	}

	@IgnoreIf({
		os.windows
	}) // Creating symlinks requires elevated privileges on Windows.
	def "get run configs uses relative gradle root when enclosing project links to the generated run configurations"() {
		given:
		def intellijProject = Files.createTempDirectory("loom-idea-sync-").toFile().canonicalFile
		def gradleRoot = new File(intellijProject, "mod")
		gradleRoot.mkdirs()
		def intellijDotIdea = new File(intellijProject, ".idea")
		intellijDotIdea.mkdirs()
		Files.createSymbolicLink(new File(intellijDotIdea, "runConfigurations").toPath(), new File(gradleRoot, ".idea/runConfigurations").toPath())
		def project = mockJavaProjectAt(gradleRoot)
		def run = mockRunConfig(project, "client", "Minecraft Client", true, true)

		when:
		def configs = IdeaSyncTask.getRunConfigs(project, [run])

		then:
		configs.size() == 1
		configs[0].runConfigXml.get() == expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod")
	}

	def "get run configs keeps PROJECT_DIR when the gradle root is the IntelliJ project"() {
		given:
		def intellijProject = Files.createTempDirectory("loom-idea-sync-").toFile().canonicalFile
		def gradleRoot = new File(intellijProject, "mod")
		gradleRoot.mkdirs()
		def gradleDotIdea = new File(gradleRoot, ".idea")
		gradleDotIdea.mkdirs()
		Files.writeString(new File(gradleDotIdea, "misc.xml").toPath(), "<project version=\"4\"/>")
		// An enclosing project may also look like an IntelliJ project, but the Gradle root's own
		// .idea directory means the existing $PROJECT_DIR$ value is correct.
		def enclosingDotIdea = new File(intellijProject, ".idea")
		enclosingDotIdea.mkdirs()
		Files.writeString(new File(enclosingDotIdea, "workspace.xml").toPath(), "<project version=\"4\"/>")
		def project = mockJavaProjectAt(gradleRoot)
		def run = mockRunConfig(project, "client", "Minecraft Client", true, true)

		when:
		def configs = IdeaSyncTask.getRunConfigs(project, [run])

		then:
		configs.size() == 1
		configs[0].runConfigXml.get() == expectedGradleRunConfigXml("Minecraft Client", ":runClient")
	}

	def "get run configs use gradle root for a subproject in a nested IntelliJ project"() {
		given:
		def intellijProject = Files.createTempDirectory("loom-idea-sync-").toFile().canonicalFile
		def gradleRoot = new File(intellijProject, "mod")
		gradleRoot.mkdirs()
		def intellijDotIdea = new File(intellijProject, ".idea")
		intellijDotIdea.mkdirs()
		Files.writeString(new File(intellijDotIdea, "misc.xml").toPath(), "<project version=\"4\"/>")
		def project = mockJavaProjectAt(gradleRoot)
		def subproject = mockJavaProject("sub", project)
		def run = mockRunConfig(subproject, "client", "Minecraft Client", true, true)

		when:
		def configs = IdeaSyncTask.getRunConfigs(subproject, [run])

		then:
		configs.size() == 1
		configs[0].launchFile.get().asFile == new File(gradleRoot, ".idea/runConfigurations/Minecraft_Client___sub__sub.xml")
		configs[0].runConfigXml.get() == expectedGradleRunConfigXml("Minecraft Client (:sub)", ":sub:runClient", "\$PROJECT_DIR\$/mod")
	}

	def "get run configs escapes the external project path in XML"() {
		given:
		def intellijProject = Files.createTempDirectory("loom-idea-sync-").toFile().canonicalFile
		def gradleRoot = new File(intellijProject, "mod & test")
		gradleRoot.mkdirs()
		def intellijDotIdea = new File(intellijProject, ".idea")
		intellijDotIdea.mkdirs()
		Files.writeString(new File(intellijDotIdea, "workspace.xml").toPath(), "<project version=\"4\"/>")
		def project = mockJavaProjectAt(gradleRoot)
		def run = mockRunConfig(project, "client", "Minecraft Client", true, true)

		when:
		def configs = IdeaSyncTask.getRunConfigs(project, [run])

		then:
		configs.size() == 1
		configs[0].runConfigXml.get() == expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod &amp; test")
	}

	def "runtime files and Mixin agent do not affect IDE JVM arguments"() {
		given:
		def project = mockJavaProject("root")
		def run = mockRunConfig(project, "client", "Minecraft Client", true, false)
		run.jvmArguments.set(["-Dexisting=true"])
		run.mods.from("extra mod.jar")
		run.mixinAgent.set(true)

		when:
		def first = DefaultRunConfigurationSettings.finialise(run, project)
		def second = DefaultRunConfigurationSettings.finialise(run, project)

		then:
		first.jvmArguments.get() == ["-Dexisting=true"]
		second.jvmArguments.get() == first.jvmArguments.get()
		run.jvmArguments.get() == ["-Dexisting=true"]
	}

	def "configure exclusions"() {
		when:
		def input = fromDummy()
		def output = IdeaSyncTask.setClasspathModificationsInXml(input, ["/path/to/file.jar"])

		then:
		output == EXPECTED
	}

	def "re-configure exclusions"() {
		when:
		def input = fromDummy()
		def output = IdeaSyncTask.setClasspathModificationsInXml(input, ["/path/to/file.jar"])
		output = IdeaSyncTask.setClasspathModificationsInXml(output, [
			"/path/to/file.jar",
			"/path/to/another.jar"
		])

		then:
		output == EXPECTED2
	}

	def "write launch file overwrites when prefer gradle task setting changes and stores backup"() {
		given:
		def project = mockJavaProject("root")
		def launchFile = project.file(".idea/runConfigurations/Minecraft_Client.xml").toPath()
		Files.createDirectories(launchFile.parent)
		Files.writeString(launchFile, expectedRunConfigXml("Minecraft Client", "root.main", "\$PROJECT_DIR\$/run"), StandardCharsets.UTF_8)

		def config = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		config.runConfigXml.set(expectedGradleRunConfigXml("Minecraft Client", ":runClient"))
		config.runConfigType.set(IntellijRunConfigWriter.GRADLE_TASK_TYPE)
		config.launchFile.set(launchFile.toFile())

		when:
		config.writeLaunchFile()

		then:
		Files.readString(launchFile, StandardCharsets.UTF_8) == expectedGradleRunConfigXml("Minecraft Client", ":runClient")
		Files.readString(launchFile.parent.resolve("backups/Minecraft_Client.xml.backup"), StandardCharsets.UTF_8) == expectedRunConfigXml("Minecraft Client", "root.main", "\$PROJECT_DIR\$/run")
	}

	def "write launch file stores unique backups across multiple mode switches"() {
		given:
		def project = mockJavaProject("root")
		def launchFile = project.file(".idea/runConfigurations/Minecraft_Client.xml").toPath()
		Files.createDirectories(launchFile.parent)
		Files.writeString(launchFile, expectedRunConfigXml("Minecraft Client", "root.main", "\$PROJECT_DIR\$/run"), StandardCharsets.UTF_8)

		def gradleConfig = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		gradleConfig.runConfigXml.set(expectedGradleRunConfigXml("Minecraft Client", ":runClient"))
		gradleConfig.runConfigType.set(IntellijRunConfigWriter.GRADLE_TASK_TYPE)
		gradleConfig.launchFile.set(launchFile.toFile())

		def applicationConfig = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		applicationConfig.runConfigXml.set(expectedRunConfigXml("Minecraft Client", "root.main", "\$PROJECT_DIR\$/run"))
		applicationConfig.runConfigType.set(IntellijRunConfigWriter.APPLICATION_TYPE)
		applicationConfig.launchFile.set(launchFile.toFile())

		when:
		gradleConfig.writeLaunchFile()
		applicationConfig.writeLaunchFile()

		then:
		Files.readString(launchFile, StandardCharsets.UTF_8) == expectedRunConfigXml("Minecraft Client", "root.main", "\$PROJECT_DIR\$/run")
		Files.readString(launchFile.parent.resolve("backups/Minecraft_Client.xml.backup"), StandardCharsets.UTF_8) == expectedRunConfigXml("Minecraft Client", "root.main", "\$PROJECT_DIR\$/run")
		Files.readString(launchFile.parent.resolve("backups/Minecraft_Client.xml.1.backup"), StandardCharsets.UTF_8) == expectedGradleRunConfigXml("Minecraft Client", ":runClient")
	}

	def "write launch file preserves existing gradle run config user changes"() {
		given:
		def project = mockJavaProject("root")
		def launchFile = project.file(".idea/runConfigurations/Minecraft_Client.xml").toPath()
		Files.createDirectories(launchFile.parent)
		def existingXml = expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/custom")
		Files.writeString(launchFile, existingXml, StandardCharsets.UTF_8)

		def config = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		config.runConfigXml.set(expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod"))
		config.runConfigType.set(IntellijRunConfigWriter.GRADLE_TASK_TYPE)
		config.launchFile.set(launchFile.toFile())

		when:
		config.writeLaunchFile()

		then:
		Files.readString(launchFile, StandardCharsets.UTF_8) == existingXml
		Files.notExists(launchFile.parent.resolve("backups/Minecraft_Client.xml.backup"))
	}

	def "write launch file migrates legacy gradle external project path while preserving user edits"() {
		given:
		def project = mockJavaProject("root")
		def launchFile = project.file(".idea/runConfigurations/Minecraft_Client.xml").toPath()
		Files.createDirectories(launchFile.parent)
		def userEdit = '<option name="scriptParameters" value="-Duser.custom=true" />'
		def legacyXml = expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$")
				.replace('<option name="scriptParameters" value="" />', userEdit)
		Files.writeString(launchFile, legacyXml, StandardCharsets.UTF_8)

		def config = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		config.runConfigXml.set(expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod"))
		config.runConfigType.set(IntellijRunConfigWriter.GRADLE_TASK_TYPE)
		config.launchFile.set(launchFile.toFile())

		when:
		config.writeLaunchFile()

		then:
		Files.readString(launchFile, StandardCharsets.UTF_8) == expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod")
				.replace('<option name="scriptParameters" value="" />', userEdit)
		Files.readString(launchFile.parent.resolve("backups/Minecraft_Client.xml.backup"), StandardCharsets.UTF_8) == legacyXml
	}

	def "write launch file leaves gradle run config using the expected external project path unchanged"() {
		given:
		def project = mockJavaProject("root")
		def launchFile = project.file(".idea/runConfigurations/Minecraft_Client.xml").toPath()
		Files.createDirectories(launchFile.parent)
		def existingXml = expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod")
		Files.writeString(launchFile, existingXml, StandardCharsets.UTF_8)

		def config = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		config.runConfigXml.set(expectedGradleRunConfigXml("Minecraft Client", ":runClient", "\$PROJECT_DIR\$/mod"))
		config.runConfigType.set(IntellijRunConfigWriter.GRADLE_TASK_TYPE)
		config.launchFile.set(launchFile.toFile())

		when:
		config.writeLaunchFile()

		then:
		Files.readString(launchFile, StandardCharsets.UTF_8) == existingXml
		Files.notExists(launchFile.parent.resolve("backups/Minecraft_Client.xml.backup"))
	}

	def "write launch file does not overwrite matching application config when other inputs change"() {
		given:
		def project = mockJavaProject("root")
		def launchFile = project.file(".idea/runConfigurations/Minecraft_Client.xml").toPath()
		Files.createDirectories(launchFile.parent)
		Files.writeString(launchFile, EXPECTED, StandardCharsets.UTF_8)

		def config = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		config.runConfigXml.set(expectedRunConfigXml("Minecraft Client Updated", "root.main", "\$PROJECT_DIR\$/custom-run"))
		config.runConfigType.set(IntellijRunConfigWriter.APPLICATION_TYPE)
		config.launchFile.set(launchFile.toFile())

		when:
		config.writeLaunchFile()

		then:
		Files.readString(launchFile, StandardCharsets.UTF_8) == IdeaSyncTask.setClasspathModificationsInXml(EXPECTED, [])
		Files.notExists(launchFile.parent.resolve("backups/Minecraft_Client.xml.backup"))
	}

	def "write launch file preserves user application options while updating classpath modifications"() {
		given:
		def project = mockJavaProject("root")
		def launchFile = project.file(".idea/runConfigurations/Minecraft_Client.xml").toPath()
		Files.createDirectories(launchFile.parent)
		Files.writeString(launchFile, rawRunConfigXml("Minecraft Client", "main.test", "\$PROJECT_DIR\$/.run", "-Duser.custom=true"), StandardCharsets.UTF_8)

		def config = project.objects.newInstance(IdeaSyncTask.IntellijRunConfig)
		config.runConfigXml.set(expectedRunConfigXml("Minecraft Client", "main.test", "\$PROJECT_DIR\$/.run", ["/path/to/file.jar"]))
		config.runConfigType.set(IntellijRunConfigWriter.APPLICATION_TYPE)
		config.launchFile.set(launchFile.toFile())

		when:
		config.writeLaunchFile()

		then:
		def writtenXml = Files.readString(launchFile, StandardCharsets.UTF_8)
		writtenXml.contains('value="-Duser.custom=true"')
		writtenXml.contains('<classpathModifications><entry exclude="true" path="/path/to/file.jar"/></classpathModifications>')
		Files.notExists(launchFile.parent.resolve("backups/Minecraft_Client.xml.backup"))
	}

	private String fromDummy() {
		String dummyConfig

		try (def input = IdeaSyncTask.class.getClassLoader().getResourceAsStream("idea_run_config_template.xml")) {
			dummyConfig = new String(input.readAllBytes(), StandardCharsets.UTF_8)
		}

		dummyConfig = dummyConfig.replace("%NAME%", "Minecraft Client")
		dummyConfig = dummyConfig.replace("%MAIN_CLASS%", "net.minecraft.client.Main")
		dummyConfig = dummyConfig.replace("%IDEA_MODULE%", "main.test")
		dummyConfig = dummyConfig.replace("%RUN_DIRECTORY%", "\$PROJECT_DIR\$/.run")
		dummyConfig = dummyConfig.replace("%PROGRAM_ARGS%", Arguments.join([]).replaceAll("\"", "&quot;"))
		dummyConfig = dummyConfig.replace("%VM_ARGS%", Arguments.join([]).replaceAll("\"", "&quot;"))
		dummyConfig = dummyConfig.replace("%IDEA_FOLDER_NAME%", "")

		return dummyConfig
	}

	private static Project mockJavaProject(String name, Project parent = null) {
		def project = parent == null ? GradleTestUtil.mockProject(name) : GradleTestUtil.mockProject(name, parent)
		project.pluginManager.apply(JavaPlugin)
		return project
	}

	private static Project mockJavaProjectAt(File projectDir) {
		def project = GradleTestUtil.mockProject(projectDir.name, projectDir)
		project.pluginManager.apply(JavaPlugin)
		return project
	}

	private static RunConfigurationInternal mockRunConfig(Project project, String name, String displayName, boolean generateRunConfig, boolean preferGradleTask) {
		def run = project.objects.newInstance(RunConfigurationInternal.class, name)
		run.isFinalised.set(true)
		run.displayName.set(displayName)
		run.jvmArguments.set([])
		run.programArguments.set([])
		run.environmentVars.set([:])
		run.runtimeEnvironment.set("client")
		run.appendProjectPathToDisplayName.set(true)
		run.sourceSet.set("main")
		run.runDirectory.set(project.file(name == "server" ? "server-run" : "run"))
		run.generateRunConfig.set(generateRunConfig)
		run.preferGradleTask.set(preferGradleTask)
		run.ideConfigFolder.set((String) null)
		run.devLaunchMainClass.set("net.minecraft.client.Main")
		return run
	}

	private static String expectedRunConfigXml(String displayName, String moduleName, String runDirectory) {
		return expectedRunConfigXml(displayName, moduleName, runDirectory, [])
	}

	private static String expectedRunConfigXml(String displayName, String moduleName, String runDirectory, List<String> exclusions) {
		def rawXml = rawRunConfigXml(displayName, moduleName, runDirectory, "")

		try {
			return IdeaSyncTask.setClasspathModificationsInXml(rawXml, exclusions)
		} catch (Exception e) {
			throw new RuntimeException(e)
		}
	}

	private static String rawRunConfigXml(String displayName, String moduleName, String runDirectory, String vmParameters) {
		return """\
<component name="ProjectRunConfigurationManager">
  <configuration default="false" name="${displayName}" type="Application" factoryName="Application" >
    <option name="MAIN_CLASS_NAME" value="net.minecraft.client.Main" />
    <module name="${moduleName}" />
    <option name="PROGRAM_PARAMETERS" value="" />
    <option name="VM_PARAMETERS" value="${vmParameters}" />
    <option name="WORKING_DIRECTORY" value="${runDirectory}/" />
    <method v="2">
      <option name="Make" enabled="true" />
    </method>
    <envs>

    </envs>
    <shortenClasspath name="ARGS_FILE" />
  </configuration>
</component>
"""
	}

	private static String expectedGradleRunConfigXml(String displayName, String taskName, String externalProjectPath = "\$PROJECT_DIR\$") {
		return """\
<component name="ProjectRunConfigurationManager">
  <configuration default="false" name="${displayName}" type="GradleRunConfiguration" factoryName="Gradle" >
    <ExternalSystemSettings>
      <option name="executionName" />
      <option name="externalProjectPath" value="${externalProjectPath}" />
      <option name="externalSystemIdString" value="GRADLE" />
      <option name="scriptParameters" value="" />
      <option name="taskDescriptions">
        <list />
      </option>
      <option name="taskNames">
        <list>
          <option value="${taskName}" />
        </list>
      </option>
      <option name="vmOptions" />
    </ExternalSystemSettings>
    <ExternalSystemDebugServerProcess>false</ExternalSystemDebugServerProcess>
    <ExternalSystemReattachDebugProcess>true</ExternalSystemReattachDebugProcess>
    <DebugAllEnabled>false</DebugAllEnabled>
    <RunAsTest>false</RunAsTest>
    <method v="2" />
  </configuration>
</component>
"""
	}

	@Language("XML")
	private static final String EXPECTED = '''
<component name="ProjectRunConfigurationManager">
  <configuration default="false" factoryName="Application" name="Minecraft Client" type="Application">
    <option name="MAIN_CLASS_NAME" value="net.minecraft.client.Main"/>
    <module name="main.test"/>
    <option name="PROGRAM_PARAMETERS" value=""/>
    <option name="VM_PARAMETERS" value=""/>
    <option name="WORKING_DIRECTORY" value="$PROJECT_DIR$/.run/"/>
    <method v="2">
      <option enabled="true" name="Make"/>
    </method>
    <envs>
      %IDEA_ENV_VARS%
    </envs>
    <shortenClasspath name="ARGS_FILE"/>
  <classpathModifications><entry exclude="true" path="/path/to/file.jar"/></classpathModifications></configuration>
</component>
'''.trim()

	@Language("XML")
	private static final String EXPECTED2 = '''
<component name="ProjectRunConfigurationManager">
  <configuration default="false" factoryName="Application" name="Minecraft Client" type="Application">
    <option name="MAIN_CLASS_NAME" value="net.minecraft.client.Main"/>
    <module name="main.test"/>
    <option name="PROGRAM_PARAMETERS" value=""/>
    <option name="VM_PARAMETERS" value=""/>
    <option name="WORKING_DIRECTORY" value="$PROJECT_DIR$/.run/"/>
    <method v="2">
      <option enabled="true" name="Make"/>
    </method>
    <envs>
      %IDEA_ENV_VARS%
    </envs>
    <shortenClasspath name="ARGS_FILE"/>
  <classpathModifications><entry exclude="true" path="/path/to/file.jar"/><entry exclude="true" path="/path/to/another.jar"/></classpathModifications></configuration>
</component>
'''.trim()
}
