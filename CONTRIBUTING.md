# Contributing to Feign
Please read [HACKING](./HACKING.md) prior to raising change.

If you would like to contribute code you can do so through GitHub by forking the repository and sending a pull request (on a branch other than `master` or `gh-pages`).

## Pull Requests
Pull requests eventually need to resolve to a single commit. The commit log should be easy to read as a change log. We use the following form to accomplish that.
* First line is a <=72 character description in present tense, explaining what this does.
  * Ex. "Fixes regression on encoding vnd headers" > "Fixed encoding bug", which forces the reader to look at code to understand impact.
* Do not include issue links in the first line as that makes pull requests look weird.
  * Ex. "Addresses #345" becomes a pull request title: "Addresses #345 #346"
* After the first line, use markdown to concisely summarize the implementation.
  * This isn't in lieu of comments, and it assumes the reader isn't intimately familiar with code structure.
* If the change closes an issue, note that at the end of the commit description ex. "Fixes #345"
  * GitHub will automatically close change with this syntax.

## Code Style

Feign code is formatted with [google-java-format](https://github.com/google/google-java-format), applied by the
[git-code-format-maven-plugin](https://github.com/Cosium/git-code-format-maven-plugin). Running a Maven build installs a
pre-commit hook that formats the files you change, and `mvn verify` fails if any file is not formatted.
`mvn clean install -Pdev` formats every file for you.
If you use IntelliJ IDEA, the [google-java-format plugin](https://plugins.jetbrains.com/plugin/8527-google-java-format)
applies the same style in the editor.

## License

By contributing your code, you agree to license your contribution under the terms of the [APLv2](./LICENSE)

All files are released with the Apache 2.0 license.

If you are adding a new file it should have a header like this:

```
/**
 * Copyright 2012 The Feign Authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
 ```
