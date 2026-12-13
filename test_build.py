import subprocess
import os

env = os.environ.copy()
env["JAVA_HOME"] = "/usr/lib/jvm/java-17-openjdk-arm64"
env["PATH"] = f"{env['JAVA_HOME']}/bin:" + env["PATH"]

# Let's run a simple gradle check or tasks list
result = subprocess.run(["./gradlew", "tasks", "--no-daemon"], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
print(result.stdout[-2000:])
print("EXIT CODE:", result.returncode)
