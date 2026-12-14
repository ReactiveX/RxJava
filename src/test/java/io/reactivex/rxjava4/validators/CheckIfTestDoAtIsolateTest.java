/*
 * Copyright (c) 2016-present, RxJava Contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in
 * compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is
 * distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See
 * the License for the specific language governing permissions and limitations under the License.
 */

package io.reactivex.rxjava4.validators;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.testsupport.TestHelper;

/**
 * Make sure the *IsolatedTest actually uses {@code @Isolated} annotation.
 */
public class CheckIfTestDoAtIsolateTest extends RxJavaTest {

    @Test
    public void checkFiles() throws Exception  {
        File f = TestHelper.findSource("Flowable");
        if (f == null) {
            System.out.println("Unable to find sources of TestHelper.findSourceDir()");
            return;
        }

        Queue<File> dirs = new ArrayDeque<>();

        StringBuilder fail = new StringBuilder();
        fail.append("Some isolated tests files do not have the @Isolated annotation: ");
        fail.append("\n");

        File parent = f.getParentFile().getParentFile();

        dirs.offer(new File(parent.getAbsolutePath().replace('\\', '/')));
        dirs.offer(new File(parent.getAbsolutePath().replace('\\', '/').replace("src/main/java", "src/test/java")));

        int total = 0;

        while (!dirs.isEmpty()) {
            f = dirs.poll();

            File[] list = f.listFiles();
            if (list != null) {

                for (File u : list) {
                    if (u.isDirectory()) {
                        dirs.offer(u);
                    } else {
                        String fileName = u.getName();
                        if (fileName.endsWith(".java") && fileName.contains("IsolatedTest")) {

                            var text = Files.readAllLines(u.toPath());
                            if (!text.stream().anyMatch(line -> "@Isolated".equals(line))) {
                                fail
                                .append(" at ")
                                .append(fileName.replace(".java", ""))
                                .append(".method(")
                                .append(fileName)
                                .append(":1")
                                .append(")\n")
                                ;
                                total++;
                            }
                        }
                    }
                }
            }
        }
        if (total != 0) {
            fail.insert(0, "Found " + total + " instances\n");
            System.out.println(fail);
            throw new AssertionError(fail.toString());
        }
    }
}
